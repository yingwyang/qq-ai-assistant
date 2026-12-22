package com.qqai.service;

import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.Collections;
import java.util.List;

/**
 * 侧边栏群列表的预聚合快照。
 *
 * <p>背景：{@code MessageRepository.recentGroupStats} 每次请求都要扫描相关群的全部历史消息
 * （MAX(server_recv_ms) + 未读计数），20 万消息量级下一条请求几十毫秒。这里改成
 * “后台定时算一次、请求只读快照”——读路径变成两次按主键/索引的点查，代价是
 * 最后消息时间与未读数最多滞后 {@code messages.recent-groups.refresh-ms} 毫秒。</p>
 *
 * <p>快照由两部分组成：</p>
 * <ul>
 *   <li>{@code chat_groups.last_recv_ms}：每个群最后一条有效消息的 server_recv_ms；</li>
 *   <li>{@code group_list_stats(user_id, group_id, unread_count)}：每个用户对每个有已读记录的群的未读数。</li>
 * </ul>
 *
 * <p>快照不可用（未启用 / 建表失败 / 尚未刷新）时 {@link #statsFor} 返回 {@code null}，
 * 由调用方回退到原来的实时聚合 SQL，行为与改造前一致。</p>
 */
@Component
public class RecentGroupStatsService {

    private static final Logger log = LoggerFactory.getLogger(RecentGroupStatsService.class);

    static final String STATS_TABLE = "group_list_stats";

    /**
     * 按群取最新有效消息，空群清零。保留完整的索引排序键，MySQL 才能在相关子查询中
     * 沿 idx_group_server_time 反向读取，避免只按时间排序时扫描整个群再 filesort。
     */
    static final String SQL_REFRESH_LAST_RECV =
            "UPDATE chat_groups g SET last_recv_ms = COALESCE((" +
            "SELECT m.server_recv_ms FROM messages m " +
            "WHERE m.group_id = g.group_id AND m.archived = 0 AND m.deleted = 0 " +
            "ORDER BY m.group_id DESC, m.server_recv_ms DESC LIMIT 1), 0)";

    /**
     * 每个用户对每个已读群的未读数。口径与 {@code MessageRepository.recentGroupStats} 完全一致：
     * server_recv_ms 大于 last_read_time（换算成毫秒）的有效消息条数；没有已读记录的群不计行，读侧按 0 处理。
     */
    static final String SQL_REFRESH_UNREAD =
            "REPLACE INTO " + STATS_TABLE + " (user_id, group_id, unread_count, refreshed_at) " +
            "SELECT s.user_id, s.group_id, COUNT(m.id), NOW() " +
            "FROM group_read_state s " +
            "LEFT JOIN messages m ON m.group_id = s.group_id " +
            "     AND m.archived = 0 AND m.deleted = 0 " +
            "     AND m.server_recv_ms > CAST(UNIX_TIMESTAMP(s.last_read_time) * 1000 AS SIGNED) " +
            "GROUP BY s.user_id, s.group_id";

    static final String SQL_STATS_FOR_USER =
            "SELECT g.group_id, COALESCE(g.last_recv_ms, 0), COALESCE(s.unread_count, 0) " +
            "FROM chat_groups g " +
            "LEFT JOIN " + STATS_TABLE + " s ON s.group_id = g.group_id AND s.user_id = ? " +
            "WHERE g.active = 1 AND g.group_id IN (%s)";

    private final JdbcTemplate jdbcTemplate;

    @Value("${messages.recent-groups.snapshot-enabled:true}")
    private boolean enabled;

    @Value("${messages.recent-groups.refresh-ms:5000}")
    private long refreshMs;

    private volatile boolean ready = false;

    public RecentGroupStatsService(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @PostConstruct
    public void init() {
        if (!enabled) {
            log.info("群列表快照未启用（messages.recent-groups.snapshot-enabled=false），走实时聚合");
            return;
        }
        if (!isMySql()) {
            // 快照建表及 REPLACE INTO 依赖 MySQL 行为，测试上下文跑 H2 时停用定时刷新。
            enabled = false;
            log.info("群列表快照跳过：当前数据库不是 MySQL");
            return;
        }
        try {
            ensureSchema();
            ready = true;
            // 启动先刷一次，避免首屏读到 last_recv_ms 为空的快照
            refresh();
            log.info("群列表快照已就绪（刷新间隔 {}ms）", refreshMs);
        } catch (Exception e) {
            ready = false;
            log.error("群列表快照初始化失败，回退实时聚合: {}", e.getMessage(), e);
        }
    }

    private boolean isMySql() {
        try (java.sql.Connection connection = jdbcTemplate.getDataSource().getConnection()) {
            String product = connection.getMetaData().getDatabaseProductName();
            return product != null && product.toLowerCase().contains("mysql");
        } catch (Exception e) {
            log.warn("群列表快照无法识别数据库类型，按非 MySQL 处理: {}", e.getMessage());
            return false;
        }
    }

    /** 定时刷新快照；与请求线程无关，失败只记日志，不影响读路径（读路径继续用上一次的快照）。 */
    @Scheduled(fixedDelayString = "${messages.recent-groups.refresh-ms:5000}", initialDelayString = "3000")
    public void refreshScheduled() {
        refresh();
    }

    void refresh() {
        if (!enabled || !ready) {
            return;
        }
        long startedAt = System.currentTimeMillis();
        try {
            int groups = jdbcTemplate.update(SQL_REFRESH_LAST_RECV);
            int reads = jdbcTemplate.update(SQL_REFRESH_UNREAD);
            log.debug("群列表快照刷新完成 groups={} readStates={} cost={}ms",
                    groups, reads, System.currentTimeMillis() - startedAt);
        } catch (Exception e) {
            // 保留上一份快照，避免读路径极化到“全 0 未读”
            log.warn("群列表快照刷新失败，沿用上一次快照: {}", e.getMessage());
        }
    }

    /**
     * 读快照。返回行格式与 {@code MessageRepository.recentGroupStats} 一致：
     * [group_id(String), last_recv_ms(Number), unread_count(Number)]。
     *
     * @return 快照不可用时返回 {@code null}，调用方应回退实时查询
     */
    public List<Object[]> statsFor(Long userId, List<String> groupIds) {
        if (!enabled || !ready || userId == null || groupIds == null || groupIds.isEmpty()) {
            return null;
        }
        try {
            StringBuilder placeholders = new StringBuilder();
            Object[] args = new Object[groupIds.size() + 1];
            args[0] = userId;
            for (int i = 0; i < groupIds.size(); i++) {
                if (i > 0) placeholders.append(',');
                placeholders.append('?');
                args[i + 1] = groupIds.get(i);
            }
            String sql = String.format(SQL_STATS_FOR_USER, placeholders);
            List<Object[]> rows = jdbcTemplate.query(sql, args, (rs, rowNum) -> new Object[]{
                    rs.getString(1),
                    rs.getLong(2),
                    rs.getLong(3)
            });
            return rows != null ? rows : Collections.emptyList();
        } catch (Exception e) {
            log.warn("群列表快照读取失败 userId={}，回退实时聚合: {}", userId, e.getMessage());
            return null;
        }
    }

    private void ensureSchema() {
        // 1. chat_groups.last_recv_ms：MySQL 不支持 ADD COLUMN IF NOT EXISTS，先查 information_schema
        Integer columnCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM information_schema.columns " +
                "WHERE table_schema = DATABASE() AND table_name = 'chat_groups' AND column_name = 'last_recv_ms'",
                Integer.class);
        if (columnCount == null || columnCount == 0) {
            jdbcTemplate.execute("ALTER TABLE chat_groups ADD COLUMN last_recv_ms BIGINT NULL");
            log.info("chat_groups 新增列 last_recv_ms");
        }

        // 2. 每用户未读快照表
        jdbcTemplate.execute("CREATE TABLE IF NOT EXISTS " + STATS_TABLE + " (" +
                "user_id BIGINT NOT NULL, " +
                "group_id VARCHAR(50) NOT NULL, " +
                "unread_count INT NOT NULL DEFAULT 0, " +
                "refreshed_at DATETIME NOT NULL, " +
                "PRIMARY KEY (user_id, group_id), " +
                "KEY idx_gls_group (group_id)" +
                ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci");
    }
}
