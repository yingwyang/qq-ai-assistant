package com.qqai.security;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.github.benmanes.caffeine.cache.Expiry;
import com.qqai.entity.TokenBlacklistEntry;
import com.qqai.repository.TokenBlacklistEntryRepository;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * JWT 黑名单服务（登出即失效）。
 *
 * <p><b>过期口径</b>：每个条目按「该 token 自己的过期时间」过期，而不是统一固定 TTL。
 * 早期实现用固定 {@code jwt.expiration}（24h）做 TTL，于是勾了「记住我」的 30 天 token
 * 在登出 24 小时后会从黑名单里消失、重新变成可用——等于没登出。
 * 现在条目寿命对齐 token 的 {@code exp}：既不早退（留漏洞）也不多留（白占内存）。</p>
 *
 * <p><b>兜底机制</b>：用户改密 / 被禁用 / 角色变更会自增 {@code users.token_version}，
 * 旧 token 因 tv 不匹配永久失效；黑名单是进程内存态，重启后「仅登出未改密」的 token 会恢复有效，
 * 因此本类只解决"生命周期对齐"，不做强一致。需要强一致时可把 JTI 迁到 Redis。</p>
 */
@Component
public class TokenBlacklistService {

    private static final Logger log = LoggerFactory.getLogger(TokenBlacklistService.class);

    private final Cache<String, Long> blacklistCache;

    /** 未知有效期时的保守保留时长：按最长 token 寿命计 */
    private final long maxTokenTtlMillis;

    private final TokenBlacklistEntryRepository repository;

    @Autowired
    public TokenBlacklistService(JwtUtil jwtUtil, TokenBlacklistEntryRepository repository) {
        this.repository = repository;
        this.maxTokenTtlMillis = Math.max(jwtUtil.getExpirationTime(), jwtUtil.getRememberMeExpirationTime());
        this.blacklistCache = Caffeine.newBuilder()
                .maximumSize(100_000)
                // value 存该 token 的过期时刻，供 Expiry 计算每条各自的寿命
                .expireAfter(new Expiry<String, Long>() {
                    @Override
                    public long expireAfterCreate(String key, Long expiresAtMillis, long currentTime) {
                        long ttlMillis = expiresAtMillis - System.currentTimeMillis();
                        return ttlMillis > 0 ? TimeUnit.MILLISECONDS.toNanos(ttlMillis) : 0L;
                    }

                    @Override
                    public long expireAfterUpdate(String key, Long expiresAtMillis, long currentTime,
                                                  long currentDuration) {
                        return expireAfterCreate(key, expiresAtMillis, currentTime);
                    }

                    @Override
                    public long expireAfterRead(String key, Long expiresAtMillis, long currentTime,
                                                long currentDuration) {
                        // 读取不刷新寿命
                        return currentDuration;
                    }
                })
                .build();
    }

    /**
     * 注销某枚 token。
     *
     * @param jti             token 唯一标识
     * @param expiresAtMillis 该 token 的过期时刻（epoch millis）；{@code <= 0} 时按最长寿命保守处理
     */
    public void invalidateJti(String jti, long expiresAtMillis) {
        if (jti == null || jti.isBlank()) {
            return;
        }
        long expiresAt = expiresAtMillis > 0 ? expiresAtMillis : System.currentTimeMillis() + maxTokenTtlMillis;
        blacklistCache.put(jti, expiresAt);
        persist(jti, expiresAt);
    }

    /** 写库；失败只记日志，内存黑名单仍然生效（单实例可用）。 */
    private void persist(String jti, long expiresAt) {
        try {
            repository.save(new TokenBlacklistEntry(jti, expiresAt));
        } catch (Exception e) {
            log.warn("JWT 黑名单写库失败（内存仍生效）: {}", e.getMessage());
        }
    }

    /**
     * 启动时把未过期的黑名单载入内存。
     * 单实例下运行期只读内存（避免每个请求查库）；重启后由这里恢复，登出不会“复活”。
     */
    @PostConstruct
    public void loadFromDatabase() {
        try {
            List<TokenBlacklistEntry> rows = repository.findByExpiresAtAfter(System.currentTimeMillis());
            for (TokenBlacklistEntry row : rows) {
                blacklistCache.put(row.getJti(), row.getExpiresAt());
            }
            if (!rows.isEmpty()) {
                log.info("JWT 黑名单已从数据库恢复 {} 条", rows.size());
            }
        } catch (Exception e) {
            log.warn("JWT 黑名单载入失败（按空黑名单启动）: {}", e.getMessage());
        }
    }

    /** 每小时清理已过期条目，避免表无限增长。 */
    @Scheduled(fixedDelay = 3_600_000L)
    @Transactional
    public void purgeExpired() {
        try {
            int removed = repository.deleteExpired(System.currentTimeMillis());
            if (removed > 0) log.debug("JWT 黑名单清理 {} 条过期记录", removed);
        } catch (Exception e) {
            log.warn("JWT 黑名单清理失败: {}", e.getMessage());
        }
    }

    /** 未知 token 有效期时的保守入口：按最长寿命保留，宁可多占内存也不提前放行 */
    public void invalidateJti(String jti) {
        invalidateJti(jti, -1L);
    }

    public boolean isJtiBlacklisted(String jti) {
        return jti != null && blacklistCache.getIfPresent(jti) != null;
    }
}
