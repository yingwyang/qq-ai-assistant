package com.qqai.service;

import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * 消息冷热分离（物理归档表）：把 messages 中超过保留期的行搬到 messages_archive。
 *
 * <p>与 MessageArchiveService 的区别：那个是「逻辑归档 + JSON 导出」，行仍留在
 * messages 里、只把 archived 置 true；本服务是把整行移到独立冷表，热表物理变小，
 * 深分页和 COUNT 的基数下降。两者可以同时开，互不依赖。</p>
 *
 * <p>为什么不按月分区：MySQL 分区表要求所有唯一键包含分区列，而 messages 的幂等键是
 * uk_group_msgid(group_id, message_id)，不含 send_time；改分区就得放弃重复入库保护。
 * 归档表不改热表结构，可灰度启停，也能随时把行搬回。</p>
 *
 * <p>搬迁按 id 分批：先 INSERT ... SELECT，再按同一批 id DELETE，每批一个事务；
 * 中途失败最多留下「归档表有、热表也有」的重复行（id 相同，读取时以热表为准），不会丢消息。</p>
 */
@Service
public class MessageColdArchiveService {

    private static final Logger log = LoggerFactory.getLogger(MessageColdArchiveService.class);

    private final JdbcTemplate jdbcTemplate;
    private final TransactionTemplate transactionTemplate;

    @Value("${archive.cold.enabled:false}")
    private boolean enabled;

    /** 保留天数：send_time 早于 now - days 的消息进入冷表 */
    @Value("${archive.cold.retention-days:180}")
    private int retentionDays;

    @Value("${archive.cold.batch-size:1000}")
    private int batchSize;

    @Value("${archive.cold.max-batches:200}")
    private int maxBatches;

    private volatile boolean available = false;

    public MessageColdArchiveService(JdbcTemplate jdbcTemplate,
                                     PlatformTransactionManager transactionManager) {
        this.jdbcTemplate = jdbcTemplate;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
    }

    @PostConstruct
    void init() {
        try {
            // LIKE 会连索引一起复制，冷表保留与热表一致的查询能力（含 FULLTEXT）
            jdbcTemplate.execute("CREATE TABLE IF NOT EXISTS messages_archive LIKE messages");
            String repaired = repairSchemaDrift();
            available = true;
            log.info("消息冷表已就绪：messages_archive（保留 {} 天，开关 {}）{}", retentionDays, enabled, repaired);
        } catch (Exception e) {
            available = false;
            log.warn("消息冷表不可用（非 MySQL 或权限不足），冷热分离已停用：{}", e.getMessage());
        }
    }

    /**
     * 补齐冷表相对热表缺的列。
     *
     * <p>{@code CREATE TABLE IF NOT EXISTS ... LIKE} 只在**第一次**建表时复制结构，
     * 热表以后加的列不会自动跟进。实测（2026-12-07 真实库）：messages 39 列、
     * messages_archive 38 列，缺 {@code media_duration}，于是
     * {@code INSERT INTO messages_archive SELECT * FROM messages} 直接报
     * {@code 1136 Column count doesn't match value count}，冷热分离一开就失败；
     * 而 {@code SELECT *} 读回来的行也缺字段，Hibernate 映射同样会炸。</p>
     *
     * <p>这里只做加法修复（ADD COLUMN），不做删除/改类型；修不干净就抛异常让
     * init() 把冷表标成不可用——宁可功能停用，也不要带着错位结构搬数据。</p>
     *
     * @return 供日志拼接的说明；无缺列时返回空串
     */
    private String repairSchemaDrift() {
        List<Map<String, Object>> missing = jdbcTemplate.queryForList(
                "SELECT h.column_name AS name, h.column_type AS type, h.is_nullable AS nullable, "
                        + "h.column_default AS def, h.extra AS extra "
                        + "FROM information_schema.columns h "
                        + "WHERE h.table_schema = DATABASE() AND h.table_name = 'messages' "
                        + "AND NOT EXISTS (SELECT 1 FROM information_schema.columns c "
                        + "WHERE c.table_schema = h.table_schema AND c.table_name = 'messages_archive' "
                        + "AND c.column_name = h.column_name) "
                        + "ORDER BY h.ordinal_position");
        if (missing.isEmpty()) {
            return "";
        }
        StringBuilder applied = new StringBuilder();
        for (Map<String, Object> col : missing) {
            String ddl = buildAddColumnDdl(col);
            jdbcTemplate.execute(ddl);
            applied.append(' ').append(col.get("name"));
            log.warn("冷表缺列已补齐: {} ← {}", col.get("name"), ddl);
        }
        Integer remain = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM information_schema.columns h "
                        + "WHERE h.table_schema = DATABASE() AND h.table_name = 'messages' "
                        + "AND NOT EXISTS (SELECT 1 FROM information_schema.columns c "
                        + "WHERE c.table_schema = h.table_schema AND c.table_name = 'messages_archive' "
                        + "AND c.column_name = h.column_name)", Integer.class);
        if (remain != null && remain > 0) {
            throw new IllegalStateException("messages_archive 与 messages 列仍不一致（缺 " + remain + " 列），冷热分离停用");
        }
        return "，已补齐缺列:" + applied;
    }

    /** 由 information_schema 的一行列定义拼 ALTER TABLE ... ADD COLUMN */
    private static String buildAddColumnDdl(Map<String, Object> col) {
        String name = String.valueOf(col.get("name"));
        String type = String.valueOf(col.get("type"));
        boolean notNull = "NO".equalsIgnoreCase(String.valueOf(col.get("nullable")));
        Object def = col.get("def");
        String extra = col.get("extra") == null ? "" : String.valueOf(col.get("extra"))
                // MySQL 8 的 DEFAULT_GENERATED 是标记而非 DDL 片段，拼进去会语法错误
                .replace("DEFAULT_GENERATED", "").trim();

        StringBuilder ddl = new StringBuilder("ALTER TABLE messages_archive ADD COLUMN `")
                .append(name).append("` ").append(type);
        if (notNull) {
            ddl.append(" NOT NULL");
        } else {
            ddl.append(" NULL");
        }
        if (def != null) {
            String text = String.valueOf(def);
            boolean expression = text.contains("(") || text.equalsIgnoreCase("CURRENT_TIMESTAMP");
            ddl.append(expression ? " DEFAULT " + text : " DEFAULT '" + text.replace("'", "''") + "'");
        }
        if (!extra.isEmpty()) {
            ddl.append(' ').append(extra);
        }
        return ddl.toString();
    }

    public boolean isAvailable() {
        return available;
    }

    public int retentionDays() {
        return retentionDays;
    }

    /** 每天 2:30 执行；开关关闭时直接返回，不产生任何查询 */
    @Scheduled(cron = "${archive.cold.cron:0 30 2 * * ?}")
    public void scheduledArchive() {
        if (!enabled) {
            log.debug("冷热分离未启用，跳过本次归档");
            return;
        }
        try {
            archiveOlderThan(retentionDays, batchSize, maxBatches);
        } catch (Exception e) {
            // 定时任务异常不能逃逸，否则调度线程记一次失败且没有可读上下文
            log.error("冷热分离执行失败（本次已搬迁的批次仍然有效）", e);
        }
    }

    /**
     * 搬迁一批（最多 batch 条）并返回实际搬迁行数；调用方循环到返回 0。
     */
    public int archiveBatch(int days, int batch) {
        if (!available || batch <= 0) {
            return 0;
        }
        LocalDateTime cutoff = LocalDateTime.now().minusDays(Math.max(days, 0));
        List<Long> ids = jdbcTemplate.queryForList(
                "SELECT id FROM messages WHERE send_time < ? ORDER BY id LIMIT ?",
                Long.class, cutoff, batch);
        if (ids.isEmpty()) {
            return 0;
        }
        Integer moved = transactionTemplate.execute(status -> {
            String placeholders = String.join(",", Collections.nCopies(ids.size(), "?"));
            Object[] args = ids.toArray();
            int inserted = jdbcTemplate.update(
                    "INSERT INTO messages_archive SELECT * FROM messages WHERE id IN (" + placeholders + ")", args);
            int deleted = jdbcTemplate.update(
                    "DELETE FROM messages WHERE id IN (" + placeholders + ")", args);
            if (inserted != deleted) {
                log.warn("归档批次数不一致：inserted={}, deleted={}（可能存在并发删除）", inserted, deleted);
            }
            return deleted;
        });
        return moved == null ? 0 : moved;
    }

    /**
     * 反复搬迁直到没有可搬的行或达到 maxBatches，返回总行数。
     */
    public int archiveOlderThan(int days, int batch, int maxBatches) {
        int total = 0;
        for (int i = 0; i < maxBatches; i++) {
            int moved = archiveBatch(days, batch);
            if (moved <= 0) {
                break;
            }
            total += moved;
        }
        if (total > 0) {
            log.info("冷热分离完成：{} 条移入 messages_archive（保留 {} 天）", total, days);
        }
        return total;
    }

    public Map<String, Object> stats() {
        if (!available) {
            return Map.of("available", false);
        }
        Long hot = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM messages", Long.class);
        Long cold = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM messages_archive", Long.class);
        return Map.of(
                "available", true,
                "hot", hot == null ? 0 : hot,
                "cold", cold == null ? 0 : cold,
                "retentionDays", retentionDays,
                "batchSize", batchSize,
                "enabled", enabled
        );
    }
}
