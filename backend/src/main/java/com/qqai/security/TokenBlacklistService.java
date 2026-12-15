package com.qqai.security;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.github.benmanes.caffeine.cache.Expiry;
import com.qqai.entity.TokenBlacklistEntry;
import com.qqai.repository.TokenBlacklistEntryRepository;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * JWT 黑名单服务（登出即失效）。
 *
 * <p><b>过期口径</b>：每个条目按「该 token 自己的过期时间」过期，而不是统一固定 TTL。
 * 早期实现用固定 {@code jwt.expiration}（24h）做 TTL，于是勾了「记住我」的 30 天 token
 * 在登出 24 小时后会从黑名单里消失、重新变成可用——等于没登出。
 * 现在条目寿命对齐 token 的 {@code exp}：既不早退（留漏洞）也不多留（白占内存）。</p>
 *
 * <p><b>存储</b>：DB（token_blacklist）持久化 + 进程内 Caffeine + Redis（启用且可用时）。
 * 登出写入三处；判断时先查本地缓存，未命中再查 Redis（跨实例可见）。Redis key 为
 * {@code qqai:jwt:blacklist:<jti>}，TTL 对齐 token 过期时刻。Redis 不可用或关闭时
 * 回退到“本地缓存 + DB 启动恢复”，单实例行为不变，多实例 Flush 期间可能短暂不同步。
 * DB 仍是事实来源：启动与每小时清理任务都会把未过期条目同步回 Redis/本地缓存。</p>
 */
@Component
public class TokenBlacklistService {

    private static final Logger log = LoggerFactory.getLogger(TokenBlacklistService.class);
    private static final String KEY_PREFIX = "qqai:jwt:blacklist:";

    private final Cache<String, Long> blacklistCache;

    /** 未知有效期时的保守保留时长：按最长 token 寿命计 */
    private final long maxTokenTtlMillis;

    private final TokenBlacklistEntryRepository repository;
    private final StringRedisTemplate redis;
    private final boolean redisEnabled;
    private final MeterRegistry meterRegistry;
    private final AtomicLong lastRedisWarnAt = new AtomicLong();

    /** 兼容旧测试/无 Redis 场景。 */
    public TokenBlacklistService(JwtUtil jwtUtil, TokenBlacklistEntryRepository repository) {
        this(jwtUtil, repository, null, false, null);
    }

    /** 兼容已有单测的四参构造（不注入指标）。 */
    public TokenBlacklistService(JwtUtil jwtUtil, TokenBlacklistEntryRepository repository,
                                 StringRedisTemplate redis, boolean redisEnabled) {
        this(jwtUtil, repository, redis, redisEnabled, null);
    }

    @Autowired
    public TokenBlacklistService(JwtUtil jwtUtil, TokenBlacklistEntryRepository repository,
                                 StringRedisTemplate redis,
                                 @Value("${app.redis.enabled:true}") boolean redisEnabled,
                                 MeterRegistry meterRegistry) {
        this.repository = repository;
        this.redis = redis;
        this.redisEnabled = redisEnabled;
        this.meterRegistry = meterRegistry;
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
        writeRedis(jti, expiresAt);
    }

    /** 写库；失败只记日志，内存黑名单仍然生效（单实例可用）。 */
    private void persist(String jti, long expiresAt) {
        try {
            repository.save(new TokenBlacklistEntry(jti, expiresAt));
        } catch (Exception e) {
            log.warn("JWT 黑名单写库失败（内存仍生效）: {}", e.getMessage());
        }
    }

    /** 写入 Redis，TTL 对齐 token 过期；失败仅告警，本地缓存与 DB 仍生效。 */
    private void writeRedis(String jti, long expiresAt) {
        if (redis == null || !redisEnabled) {
            return;
        }
        long ttlMillis = expiresAt - System.currentTimeMillis();
        if (ttlMillis <= 0) {
            return;
        }
        Timer.Sample sample = meterRegistry != null ? Timer.start(meterRegistry) : null;
        try {
            redis.opsForValue().set(KEY_PREFIX + jti, "1", Duration.ofMillis(ttlMillis));
        } catch (Exception e) {
            recordFallback();
            warnRedis("JWT 黑名单写 Redis 失败（本地缓存与 DB 仍生效）: " + e.getMessage());
        } finally {
            if (sample != null) {
                sample.stop(meterRegistry.timer("qqai.redis.command",
                        "component", "jwt-blacklist", "op", "write"));
            }
        }
    }

    /**
     * 启动时把未过期的黑名单载入内存与 Redis。
     * 重启后由这里恢复，登出不会“复活”。
     */
    @PostConstruct
    public void loadFromDatabase() {
        try {
            List<TokenBlacklistEntry> rows = repository.findByExpiresAtAfter(System.currentTimeMillis());
            for (TokenBlacklistEntry row : rows) {
                blacklistCache.put(row.getJti(), row.getExpiresAt());
                writeRedis(row.getJti(), row.getExpiresAt());
            }
            if (!rows.isEmpty()) {
                log.info("JWT 黑名单已从数据库恢复 {} 条", rows.size());
            }
        } catch (Exception e) {
            log.warn("JWT 黑名单载入失败（按空黑名单启动）: {}", e.getMessage());
        }
    }

    /** 每小时清理已过期条目，并顺带把未过期条目同步回 Redis（Redis 独立重启后可自愈）。 */
    @Scheduled(fixedDelay = 3_600_000L)
    @Transactional
    public void purgeExpired() {
        try {
            int removed = repository.deleteExpired(System.currentTimeMillis());
            if (removed > 0) log.debug("JWT 黑名单清理 {} 条过期记录", removed);
        } catch (Exception e) {
            log.warn("JWT 黑名单清理失败: {}", e.getMessage());
        }
        if (redis != null && redisEnabled) {
            try {
                List<TokenBlacklistEntry> rows = repository.findByExpiresAtAfter(System.currentTimeMillis());
                for (TokenBlacklistEntry row : rows) {
                    blacklistCache.put(row.getJti(), row.getExpiresAt());
                    writeRedis(row.getJti(), row.getExpiresAt());
                }
            } catch (Exception e) {
                recordFallback();
                warnRedis("JWT 黑名单 Redis 同步失败: " + e.getMessage());
            }
        }
    }

    /** 未知 token 有效期时的保守入口：按最长寿命保留，宁可多占内存也不提前放行 */
    public void invalidateJti(String jti) {
        invalidateJti(jti, -1L);
    }

    public boolean isJtiBlacklisted(String jti) {
        if (jti == null) {
            return false;
        }
        if (blacklistCache.getIfPresent(jti) != null) {
            return true;
        }
        if (redis != null && redisEnabled) {
            Timer.Sample sample = meterRegistry != null ? Timer.start(meterRegistry) : null;
            try {
                if (Boolean.TRUE.equals(redis.hasKey(KEY_PREFIX + jti))) {
                    // 其他实例已注销：按最长寿命保守放入本地缓存，后续请求不再查 Redis
                    blacklistCache.put(jti, System.currentTimeMillis() + maxTokenTtlMillis);
                    return true;
                }
            } catch (Exception e) {
                recordFallback();
                warnRedis("JWT 黑名单读 Redis 失败，按本地缓存判断: " + e.getMessage());
            } finally {
                if (sample != null) {
                    sample.stop(meterRegistry.timer("qqai.redis.command",
                            "component", "jwt-blacklist", "op", "read"));
                }
            }
        }
        return false;
    }

    /** Redis 故障时避免每个请求刷日志：同类告警最多每分钟一条。 */
    private void warnRedis(String message) {
        long now = System.currentTimeMillis();
        long last = lastRedisWarnAt.get();
        if (now - last > 60_000L && lastRedisWarnAt.compareAndSet(last, now)) {
            log.warn(message);
        }
    }

    /** 回退次数计数（Micrometer），便于 Prometheus 告警。 */
    private void recordFallback() {
        if (meterRegistry != null) {
            meterRegistry.counter("qqai.redis.fallback", "component", "jwt-blacklist").increment();
        }
    }
}
