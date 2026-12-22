package com.qqai.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 侧边栏群列表快照：读路径要回退、刷新路径要跳过未启用状态。
 *
 * <p>快照的价值全在“读得快”，所以这里只钉三件事：可用时走快照、不可用时返回 null 让调用方回退、
 * 未启用时既不复建表也不刷新。</p>
 */
class RecentGroupStatsServiceTest {

    private JdbcTemplate jdbc = mock(JdbcTemplate.class);

    private RecentGroupStatsService service(boolean enabled, boolean ready) {
        RecentGroupStatsService s = new RecentGroupStatsService(jdbc);
        ReflectionTestUtils.setField(s, "enabled", enabled);
        ReflectionTestUtils.setField(s, "ready", ready);
        ReflectionTestUtils.setField(s, "refreshMs", 5000L);
        return s;
    }

    @Test
    @DisplayName("快照可用时按 group_id 返回 last_recv 与未读")
    @SuppressWarnings("unchecked")
    void statsForReturnsSnapshotRowsWhenReady() {
        List<Object[]> rows = new ArrayList<>();
        rows.add(new Object[]{"1121567934", 1796577447643L, 14L});
        rows.add(new Object[]{"674405515", 0L, 0L});
        doReturn(rows).when(jdbc).query(anyString(), any(Object[].class), any(RowMapper.class));

        List<Object[]> result = service(true, true).statsFor(2L, Arrays.asList("1121567934", "674405515"));

        assertEquals(2, result.size());
        assertEquals("1121567934", result.get(0)[0]);
        assertEquals(14L, result.get(0)[2]);
        assertEquals(0L, result.get(1)[1]);
    }

    @Test
    @DisplayName("未启用或未就绪时返回 null，调用方回退实时聚合")
    void statsForReturnsNullWhenUnavailable() {
        assertNull(service(false, true).statsFor(2L, Arrays.asList("1")), "未启用应回退");
        assertNull(service(true, false).statsFor(2L, Arrays.asList("1")), "未就绪应回退");
        assertNull(service(true, true).statsFor(2L, new ArrayList<>()), "空群列表不必查");
        assertNull(service(true, true).statsFor(null, Arrays.asList("1")), "无用户不必查");
    }

    @Test
    @DisplayName("SQL 异常时返回 null，不让请求失败")
    void statsForFallsBackOnException() {
        when(jdbc.query(anyString(), any(Object[].class), any(RowMapper.class)))
                .thenThrow(new org.springframework.dao.DataAccessResourceFailureException("db down"));

        assertNull(service(true, true).statsFor(2L, Arrays.asList("1121567934")));
    }

    @Test
    @DisplayName("刷新一次执行“清零/回填最后消息”和“重算未读”两条语句")
    void refreshRunsBothStatements() {
        when(jdbc.update(anyString())).thenReturn(1);

        service(true, true).refresh();

        verify(jdbc, times(2)).update(anyString());
    }

    @Test
    @DisplayName("未启用时不刷新、不建表")
    void refreshSkippedWhenDisabled() {
        service(false, true).refresh();

        verify(jdbc, never()).update(anyString());
    }

    @Test
    @DisplayName("刷新语句的口径：只算未归档未删除消息，未读以 last_read_time 为界")
    void refreshSqlKeepsOriginalSemantics() {
        when(jdbc.update(anyString())).thenReturn(1);
        service(true, true).refresh();

        org.mockito.ArgumentCaptor<String> sql = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(jdbc, times(2)).update(sql.capture());
        String lastRecv = sql.getAllValues().get(0);
        String unread = sql.getAllValues().get(1);

        assertTrue(lastRecv.contains("m.group_id = g.group_id"), lastRecv);
        assertTrue(lastRecv.contains("ORDER BY m.group_id DESC, m.server_recv_ms DESC LIMIT 1"), lastRecv);
        assertTrue(lastRecv.contains("m.archived = 0 AND m.deleted = 0"), lastRecv);
        assertTrue(unread.contains("COUNT(m.id)"), unread);
        assertTrue(unread.contains("UNIX_TIMESTAMP(s.last_read_time) * 1000"), unread);
        assertTrue(unread.contains("REPLACE INTO group_list_stats"), unread);
    }

    @Test
    @DisplayName("真实更新按群取最新有效时间，重复群行一致，群清空后不残留旧值")
    void refreshLastRecvPreservesGroupSemantics() {
        var db = new SingleConnectionDataSource("jdbc:h2:mem:;MODE=MySQL", true);
        try {
            var sql = new JdbcTemplate(db);
            sql.execute("CREATE TABLE chat_groups (id INT PRIMARY KEY, group_id INT, last_recv_ms BIGINT)");
            sql.execute("CREATE TABLE messages (group_id INT, server_recv_ms BIGINT, archived INT, deleted INT, recalled INT)");
            sql.update("INSERT INTO chat_groups VALUES (1,1,99),(2,1,99),(3,2,99),(4,3,99),(5,4,99)");
            sql.update("INSERT INTO messages VALUES (1,10,0,0,0),(1,10,0,0,0),(1,12,1,0,0),"
                    + "(1,15,0,1,0),(2,20,0,0,1),(2,19,0,0,0),(4,NULL,0,0,0)");
            String times = "SELECT last_recv_ms FROM chat_groups ORDER BY id";
            sql.update(RecentGroupStatsService.SQL_REFRESH_LAST_RECV);
            assertEquals(List.of(10L, 10L, 20L, 0L, 0L), sql.queryForList(times, Long.class));
            sql.update("UPDATE messages SET deleted=1 WHERE group_id=1");
            sql.update(RecentGroupStatsService.SQL_REFRESH_LAST_RECV);
            assertEquals(List.of(0L, 0L, 20L, 0L, 0L), sql.queryForList(times, Long.class));
        } finally {
            db.destroy();
        }
    }
}
