package com.qqai.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 冷表结构漂移：CREATE TABLE IF NOT EXISTS ... LIKE 不会跟进热表后加的列。
 * 实测真实库缺 media_duration → INSERT ... SELECT * 报 1136，所以启动时必须补列或停用。
 */
class MessageColdArchiveSchemaTest {

    private JdbcTemplate jdbcTemplate;
    private MessageColdArchiveService service;

    @BeforeEach
    void setUp() {
        jdbcTemplate = mock(JdbcTemplate.class);
        service = new MessageColdArchiveService(jdbcTemplate, mock(PlatformTransactionManager.class));
        ReflectionTestUtils.setField(service, "enabled", true);
        ReflectionTestUtils.setField(service, "retentionDays", 180);
        ReflectionTestUtils.setField(service, "batchSize", 1000);
        ReflectionTestUtils.setField(service, "maxBatches", 200);
    }

    private static Map<String, Object> column(String name, String type, String nullable, Object def, String extra) {
        // 用可空 Map：def=null 表示「没有默认值」，不能写成空串（否则会拼出 DEFAULT ''）
        Map<String, Object> col = new java.util.LinkedHashMap<>();
        col.put("name", name);
        col.put("type", type);
        col.put("nullable", nullable);
        col.put("def", def);
        col.put("extra", extra == null ? "" : extra);
        return col;
    }

    @Test
    void addsColumnsMissingFromArchiveTable() {
        when(jdbcTemplate.queryForList(anyString()))
                .thenReturn(List.of(column("media_duration", "int", "YES", null, null)));
        when(jdbcTemplate.queryForObject(anyString(), eq(Integer.class))).thenReturn(0);

        service.init();

        assertTrue(service.isAvailable());
        ArgumentCaptor<String> ddl = ArgumentCaptor.forClass(String.class);
        verify(jdbcTemplate, org.mockito.Mockito.atLeast(2)).execute(ddl.capture());
        assertTrue(ddl.getAllValues().get(0).startsWith("CREATE TABLE IF NOT EXISTS messages_archive"),
                "先建表");
        assertTrue(ddl.getAllValues().stream()
                        .anyMatch(s -> s.equals("ALTER TABLE messages_archive ADD COLUMN `media_duration` int NULL")),
                "缺列应补成可空 int，实际 DDL: " + ddl.getAllValues());
    }

    @Test
    void notNullColumnWithDefaultKeepsDefault() {
        when(jdbcTemplate.queryForList(anyString()))
                .thenReturn(List.of(column("bot_flag", "tinyint", "NO", "0", "")));
        when(jdbcTemplate.queryForObject(anyString(), eq(Integer.class))).thenReturn(0);

        service.init();

        verify(jdbcTemplate).execute("ALTER TABLE messages_archive ADD COLUMN `bot_flag` tinyint NOT NULL DEFAULT '0'");
    }

    @Test
    void disablesFeatureWhenDriftCannotBeRepaired() {
        when(jdbcTemplate.queryForList(anyString()))
                .thenReturn(List.of(column("media_duration", "int", "YES", null, null)));
        // 补完之后复查仍缺 1 列
        when(jdbcTemplate.queryForObject(anyString(), eq(Integer.class))).thenReturn(1);

        service.init();

        assertFalse(service.isAvailable(), "结构不一致时必须停用，不能带着错位结构搬数据");
    }

    @Test
    void doesNothingBeyondCreateWhenSchemasMatch() {
        when(jdbcTemplate.queryForList(anyString())).thenReturn(List.of());

        service.init();

        assertTrue(service.isAvailable());
        verify(jdbcTemplate).execute("CREATE TABLE IF NOT EXISTS messages_archive LIKE messages");
        verify(jdbcTemplate, never()).execute(org.mockito.ArgumentMatchers.startsWith("ALTER TABLE"));
        verify(jdbcTemplate, never()).queryForObject(anyString(), eq(Integer.class));
    }

    /**
     * 第二类漂移：列都在、但热表把 int 放宽成 bigint。INSERT ... SELECT * 不报错，
     * 但超范围的值被静默截断，所以启动时必须按主表定义 MODIFY。
     */
    @Test
    void alignsColumnTypeDriftWithModify() {
        when(jdbcTemplate.queryForList(org.mockito.ArgumentMatchers.contains("NOT EXISTS")))
                .thenReturn(List.of());
        when(jdbcTemplate.queryForList(org.mockito.ArgumentMatchers.contains("h.column_type <> c.column_type")))
                .thenReturn(List.of(column("like_count", "bigint", "NO", "0", "")));
        when(jdbcTemplate.queryForObject(anyString(), eq(Integer.class))).thenReturn(0);

        service.init();

        assertTrue(service.isAvailable());
        verify(jdbcTemplate).execute(
                "ALTER TABLE messages_archive MODIFY COLUMN `like_count` bigint NOT NULL DEFAULT '0'");
    }

    /** varchar 列必须连字符集/排序规则一起对齐，否则主表与冷表比较/去重规则不一致 */
    @Test
    void modifyKeepsCharsetAndCollationForTextColumns() {
        Map<String, Object> col = column("content", "varchar(2048)", "YES", null, "");
        col.put("charset", "utf8mb4");
        col.put("collation", "utf8mb4_unicode_ci");
        when(jdbcTemplate.queryForList(org.mockito.ArgumentMatchers.contains("NOT EXISTS")))
                .thenReturn(List.of());
        when(jdbcTemplate.queryForList(org.mockito.ArgumentMatchers.contains("h.column_type <> c.column_type")))
                .thenReturn(List.of(col));
        when(jdbcTemplate.queryForObject(anyString(), eq(Integer.class))).thenReturn(0);

        service.init();

        verify(jdbcTemplate).execute(
                "ALTER TABLE messages_archive MODIFY COLUMN `content` varchar(2048) "
                        + "CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci NULL");
    }

    /** 类型改不动（例如冷表已有超范围数据，严格模式拒绝截断）时宁可停用 */
    @Test
    void disablesFeatureWhenTypeDriftCannotBeAligned() {
        when(jdbcTemplate.queryForList(org.mockito.ArgumentMatchers.contains("NOT EXISTS")))
                .thenReturn(List.of());
        when(jdbcTemplate.queryForList(org.mockito.ArgumentMatchers.contains("h.column_type <> c.column_type")))
                .thenReturn(List.of(column("like_count", "bigint", "NO", "0", "")));
        org.mockito.Mockito.doThrow(new RuntimeException("Data truncated for column 'like_count'"))
                .when(jdbcTemplate).execute(org.mockito.ArgumentMatchers.startsWith("ALTER TABLE messages_archive MODIFY"));

        service.init();

        assertFalse(service.isAvailable(), "类型对不齐就不能搬数据");
    }

    /** 改完复查仍有差异（并发 DDL 或权限受限）也停用 */
    @Test
    void disablesFeatureWhenTypeDriftRemains() {
        when(jdbcTemplate.queryForList(org.mockito.ArgumentMatchers.contains("NOT EXISTS")))
                .thenReturn(List.of());
        when(jdbcTemplate.queryForList(org.mockito.ArgumentMatchers.contains("h.column_type <> c.column_type")))
                .thenReturn(List.of(column("like_count", "bigint", "NO", "0", "")));
        when(jdbcTemplate.queryForObject(anyString(), eq(Integer.class))).thenReturn(1);

        service.init();

        assertFalse(service.isAvailable());
    }

    @Test
    void unavailableWhenCreateTableFails() {
        org.mockito.Mockito.doThrow(new RuntimeException("Table 'messages' doesn't exist"))
                .when(jdbcTemplate).execute(anyString());

        service.init();

        assertFalse(service.isAvailable());
        assertEquals(false, service.isAvailable());
    }
}
