package com.qqai.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.startsWith;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 下架链的边界：冷备只允许搬「已逻辑归档」的行（{@code archived = 1}），
 * 且不再自带 cron —— 开关关闭时连查询都不产生。
 *
 * <p>这两个断言守的是同一条不变量：{@code archived=1} 是下架的唯一入口，
 * 冷表只做物理瘦身。少了 WHERE 谓词，冷备就会越过逻辑归档把仍算在线的行搬走；
 * 少了开关短路，关掉的冷备仍会每天扫一遍 messages。</p>
 */
class MessageColdArchiveChainTest {

    private JdbcTemplate jdbcTemplate;
    private MessageColdArchiveService service;

    @BeforeEach
    void setUp() {
        jdbcTemplate = mock(JdbcTemplate.class);
        service = new MessageColdArchiveService(jdbcTemplate, mock(PlatformTransactionManager.class));
        ReflectionTestUtils.setField(service, "available", true);
        ReflectionTestUtils.setField(service, "enabled", false);
        ReflectionTestUtils.setField(service, "retentionDays", 180);
        ReflectionTestUtils.setField(service, "batchSize", 1000);
        ReflectionTestUtils.setField(service, "maxBatches", 200);
    }

    @Test
    void archiveBatchOnlySelectsSoftArchivedRows() {
        when(jdbcTemplate.queryForList(anyString(), any(Class.class), any(Object[].class)))
                .thenReturn(List.of(7L, 8L));
        when(jdbcTemplate.update(startsWith("INSERT INTO messages_archive"), any(Object[].class))).thenReturn(2);
        when(jdbcTemplate.update(startsWith("DELETE FROM messages"), any(Object[].class))).thenReturn(2);

        service.archiveBatch(180, 100);

        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(jdbcTemplate).queryForList(sql.capture(), any(Class.class), any(Object[].class));
        String select = sql.getValue();
        assertTrue(select.startsWith("SELECT id FROM messages WHERE archived = 1 AND send_time < ?"),
                "冷备选行必须带 archived = 1：" + select);
    }

    @Test
    void chainIsNoOpWhenDisabledEvenIfAvailable() {
        ReflectionTestUtils.setField(service, "enabled", false);

        int moved = service.archiveAfterLogicalArchive();

        assertEquals(0, moved);
        verify(jdbcTemplate, never()).queryForList(anyString(), any(Class.class), any(Object[].class));
    }

    @Test
    void chainMovesWhenEnabledAndStopsAtEmptyBatch() {
        ReflectionTestUtils.setField(service, "enabled", true);
        when(jdbcTemplate.queryForList(anyString(), any(Class.class), any(Object[].class)))
                .thenReturn(List.of(1L), List.of());
        when(jdbcTemplate.update(startsWith("INSERT INTO messages_archive"), any(Object[].class))).thenReturn(1);
        when(jdbcTemplate.update(startsWith("DELETE FROM messages"), any(Object[].class))).thenReturn(1);

        int moved = service.archiveAfterLogicalArchive();

        assertEquals(1, moved);
    }
}
