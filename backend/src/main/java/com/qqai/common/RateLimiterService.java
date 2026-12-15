package com.qqai.common;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 限流器（固定窗口计数）。
 *
 * <p>启用 Redis（app.redis.enabled=true 且可连接）时用一条 Lua 脚本原子执行
 * INCR + 首次 EXPIRE，多实例共享同一计数；Redis 不可用或关闭时自动回退到进程内
 * Caffeine 计数（语义与原来一致，但只在单实例内有效）。</p>
 *
 * <p>内存实现：旧实现是 {@code ConcurrentHashMap<String, ArrayDeque<Instant>>}——
 * 两个问题——</p>
 *  1. `ArrayDeque` 非线程安全，却被并发 `pollFirst` / `offerLast`（滑动窗口清理与写入竞态），
 *     高并发下可能抛异常或算错计数，等于限流可被绕过；
 *  2. 空 key 的清理依赖"恰好读到空队列"，实际会随不同 IP/用户名无限增长（内存泄漏）。
 * Caffeine 提供线程安全的原子计数与 `expireAfterWrite` 自动过期，两个问题一起解决。
 *
 * <p>语义：固定窗口（每个 key 首次请求起算 windowMinutes；Redis key 为
 * {@code qqai:rl:<windowMinutes>:<key>}，TTL 为窗口秒数）。</p>
 */
@Component
public class RateLimiterService {

    private static final Logger log = LoggerFactory.getLogger(RateLimiterService.class);
    private static final String KEY_PREFIX = "qqai:rl:";

    /** 原子计数：第一次 INCR 时设置窗口过期，避免 INCR 成功而 EXPIRE 丢失留下永久 key。 */
    private static final DefaultRedisScript<Long> INCR_EXPIRE = new DefaultRedisScript<>(
            "local c = redis.call('INCR', KEYS[1]) " +
                    "if c == 1 then redis.call('EXPIRE', KEYS[1], ARGV[1]) end " +
                    "return c",
            Long.class);

    /** 不同窗口长度各用一个计数器缓存，避免把 1 分钟窗口和 10 分钟窗口混在一起 */
    private final Cache<Integer, Cache<String, AtomicInteger>> windowCaches = Caffeine.newBuilder()
            .maximumSize(16)
            .expireAfterAccess(Duration.ofHours(1))
            .build();

    private final StringRedisTemplate redis;
    private final boolean redisEnabled;
    private final MeterRegistry meterRegistry;
    private final AtomicLong lastRedisWarnAt = new AtomicLong();

    /** 兼容旧测试/无 Redis 场景：纯内存实现。 */
    public RateLimiterService() {
        this(null, false, null);
    }

    public RateLimiterService(StringRedisTemplate redis, boolean redisEnabled) {
        this(redis, redisEnabled, null);
    }

    @Autowired
    public RateLimiterService(StringRedisTemplate redis,
                              @Value("${app.redis.enabled:true}") boolean redisEnabled,
                              MeterRegistry meterRegistry) {
        this.redis = redis;
        this.redisEnabled = redisEnabled;
        this.meterRegistry = meterRegistry;
    }

    /**
     * 是否放行本次请求。
     *
     * @param key           限流键（如 "login:1.2.3.4:admin"）
     * @param maxRequests   窗口内允许的最大次数
     * @param windowMinutes 窗口长度（分钟，至少按 1 分钟计）
     */
    public boolean isAllowed(String key, int maxRequests, int windowMinutes) {
        if (key == null || key.isBlank() || maxRequests <= 0) {
            return false;
        }
        int window = Math.max(1, windowMinutes);

        if (redis != null && redisEnabled) {
            Timer.Sample sample = meterRegistry != null ? Timer.start(meterRegistry) : null;
            try {
                String redisKey = KEY_PREFIX + window + ":" + key;
                Long count = redis.execute(INCR_EXPIRE, List.of(redisKey), String.valueOf(window * 60L));
                if (count != null) {
                    return count <= maxRequests;
                }
                recordFallback("rate-limiter");
                warnRedis("Redis 限流返回空值，回退内存计数");
            } catch (Exception e) {
                recordFallback("rate-limiter");
                warnRedis("Redis 限流失败，回退内存计数: " + e.getMessage());
            } finally {
                if (sample != null) {
                    sample.stop(meterRegistry.timer("qqai.redis.command",
                            "component", "rate-limiter", "op", "incr"));
                }
            }
        }

        Cache<String, AtomicInteger> counters = windowCaches.get(window, w -> Caffeine.newBuilder()
                .maximumSize(100_000)
                .expireAfterWrite(Duration.ofMinutes(w))
                .build());
        AtomicInteger counter = counters.get(key, k -> new AtomicInteger());
        return counter.incrementAndGet() <= maxRequests;
    }

    /** Redis 故障时避免每个请求刷日志：同类告警最多每分钟一条。 */
    private void warnRedis(String message) {
        long now = System.currentTimeMillis();
        long last = lastRedisWarnAt.get();
        if (now - last > 60_000L && lastRedisWarnAt.compareAndSet(last, now)) {
            log.warn(message);
        }
    }

    /** 回退次数计数（Micrometer），便于 Prometheus 告警：Redis 故障时 qqai_redis_fallback_total 增加。 */
    private void recordFallback(String component) {
        if (meterRegistry != null) {
            meterRegistry.counter("qqai.redis.fallback", "component", component).increment();
        }
    }
}
