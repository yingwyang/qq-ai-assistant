package com.qqai.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.startsWith;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 冷表回搬（restore）与重复行统计：回搬要可重复执行、不丢行，
 * 与热表唯一键冲突的冷表行必须留在原地并被 stats 暴露。
 */
class MessageColdArchiveRestoreTest {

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
    void restoreBatchPutsNewestRowsBackAndDeletesOnlyRestoredOnes() {
        when(jdbcTemplate.queryForList(startsWith("SELECT id FROM messages_archive ORDER BY id DESC"), eq(Long.class),
                any(Object[].class))).thenReturn(List.of(9L, 8L));
        when(jdbcTemplate.update(startsWith("INSERT IGNORE INTO messages"), any(Object[].class))).thenReturn(2);
        when(jdbcTemplate.update(startsWith("DELETE a FROM messages_archive"), any(Object[].class))).thenReturn(2);

        int restored = service.restoreBatch(2);

        assertEquals(2, restored);
        verify(jdbcTemplate).update(
                eq("INSERT IGNORE INTO messages SELECT * FROM messages_archive WHERE id IN (?,?)"),
                any(Object[].class));
        // 只删除「确实回到热表」的行：JOIN 条件保证与热表冲突的冷表行留在原地
        verify(jdbcTemplate).update(
                eq("DELETE a FROM messages_archive a JOIN messages m ON m.id = a.id WHERE a.id IN (?,?)"),
                any(Object[].class));
    }

    /** 冷表里有热表唯一键冲突的行：inserted=1 而 delete=1，其余行保留待排查 */
    @Test
    void restoreKeepsConflictingColdRows() {
        when(jdbcTemplate.queryForList(startsWith("SELECT id FROM messages_archive ORDER BY id DESC"), eq(Long.class),
                any(Object[].class))).thenReturn(List.of(9L, 8L));
        when(jdbcTemplate.update(startsWith("INSERT IGNORE INTO messages"), any(Object[].class))).thenReturn(1);
        when(jdbcTemplate.update(startsWith("DELETE a FROM messages_archive"), any(Object[].class))).thenReturn(1);

        assertEquals(1, service.restoreBatch(2), "只报告真正回到热表的行数");
    }

    @Test
    void restoreNewestStopsWhenColdTableIsEmpty() {
        when(jdbcTemplate.queryForList(startsWith("SELECT id FROM messages_archive ORDER BY id DESC"), eq(Long.class),
                any(Object[].class))).thenReturn(List.of(5L));
        when(jdbcTemplate.update(startsWith("INSERT IGNORE INTO messages"), any(Object[].class))).thenReturn(1);
        when(jdbcTemplate.update(startsWith("DELETE a FROM messages_archive"), any(Object[].class))).thenReturn(1, 0);
        when(jdbcTemplate.queryForList(startsWith("SELECT id FROM messages_archive ORDER BY id DESC"), eq(Long.class),
                any(Object[].class))).thenReturn(List.of(5L), List.of());

        int restored = service.restoreNewest(1, 5);

        assertEquals(1, restored, "第二轮取不到 id 就停，不空转");
    }

    @Test
    void statsReportsHotColdAndDuplicateCounts() {
        when(jdbcTemplate.queryForObject(eq("SELECT COUNT(*) FROM messages"), eq(Long.class))).thenReturn(100L);
        when(jdbcTemplate.queryForObject(eq("SELECT COUNT(*) FROM messages_archive"), eq(Long.class))).thenReturn(20L);
        when(jdbcTemplate.queryForObject(
                eq("SELECT COUNT(*) FROM messages_archive a JOIN messages m ON m.id = a.id"), eq(Long.class)))
                .thenReturn(3L);

        Map<String, Object> stats = service.stats();

        assertEquals(100L, stats.get("hot"));
        assertEquals(20L, stats.get("cold"));
        assertEquals(3L, stats.get("duplicates"));
        assertEquals(180, stats.get("retentionDays"));
    }

    @Test
    void restoreIsNoopWhenColdArchiveUnavailable() {
        ReflectionTestUtils.setField(service, "available", false);

        assertEquals(0, service.restoreBatch(100));
        assertEquals(0, service.restoreNewest(100, 10));
        verify(jdbcTemplate, org.mockito.Mockito.never()).queryForList(anyString(), eq(Long.class), any());
    }
}
