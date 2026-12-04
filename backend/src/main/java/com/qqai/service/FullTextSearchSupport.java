package com.qqai.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * MySQL FULLTEXT(ngram) 搜索支持探测/初始化。
 *
 * <p>启动时检查 messages 表是否有 ft_messages_content；没有则按配置自动创建。
 * 非 MySQL（测试用 H2）或创建失败时 available=false，搜索自动回退 LIKE。</p>
 */
@Component
public class FullTextSearchSupport implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(FullTextSearchSupport.class);
    private static final String INDEX_NAME = "ft_messages_content";

    private final JdbcTemplate jdbcTemplate;
    private final Environment environment;
    private volatile boolean available = false;

    public FullTextSearchSupport(JdbcTemplate jdbcTemplate, Environment environment) {
        this.jdbcTemplate = jdbcTemplate;
        this.environment = environment;
    }

    @Override
    public void run(ApplicationArguments args) {
        String autoCreate = environment.getProperty("search.fulltext.auto-create", "true");
        try (var conn = jdbcTemplate.getDataSource().getConnection()) {
            String product = conn.getMetaData().getDatabaseProductName();
            if (product == null || !product.toLowerCase().contains("mysql")) {
                log.info("FULLTEXT 搜索跳过：数据库为 {}", product);
                return;
            }
            Integer count = jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM information_schema.statistics WHERE table_schema = DATABASE() "
                            + "AND table_name = 'messages' AND index_name = ?",
                    Integer.class, INDEX_NAME);
            if (count == null || count == 0) {
                if (!"true".equalsIgnoreCase(autoCreate)) {
                    log.warn("FULLTEXT 索引不存在且 auto-create=false，搜索回退 LIKE");
                    return;
                }
                jdbcTemplate.execute("ALTER TABLE messages ADD FULLTEXT INDEX " + INDEX_NAME
                        + " (content) WITH PARSER ngram");
                log.info("FULLTEXT 索引已创建: {}", INDEX_NAME);
            }
            available = true;
            log.info("FULLTEXT 搜索可用: {}", INDEX_NAME);
        } catch (Exception e) {
            available = false;
            log.warn("FULLTEXT 搜索不可用，回退 LIKE: {}", e.getMessage());
        }
    }

    public boolean isAvailable() { return available; }

    /** 运行期遇到 SQL 错误时降级，避免每次请求都重试。 */
    public void markUnavailable() { available = false; }
}
