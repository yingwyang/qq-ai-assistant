package com.qqai.im.official;

import com.qqai.exception.BizException;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 官方被动回复的 msg_seq 分配器。
 *
 * <p>官方要求同一 source message 的多次被动回复使用不同 msg_seq，否则会命中
 * 「消息被去重」(40054005)。文本回复、TTS 语音、重试都必须走这里取号。</p>
 *
 * <p>默认启用 Redis（app.redis.enabled=true 且可连接）时用 Lua 原子执行
 * INCR + EXPIRE，key {@code qqai:official:seq:<groupOpenid>:<sourceMessageId>}，
 * 最后一次使用后 1 小时过期；多实例共享同一序号。Redis 不可用/关闭时回退进程内计数
 * （单实例语义与旧实现一致）。</p>
 */
@Component
public class OfficialReplySequencer {

    private static final Logger log = LoggerFactory.getLogger(OfficialReplySequencer.class);
    private static final String KEY_PREFIX = "qqai:official:seq:";
    /** 与旧实现“1 小时未使用可清理”对齐 */
    private static final long SEQ_TTL_SECONDS = 60 * 60L;

    /** 原子取号并刷新过期时间。 */
    private static final DefaultRedisScript<Long> INCR_EXPIRE = new DefaultRedisScript<>(
            "local c = redis.call('INCR', KEYS[1]) " +
                    "redis.call('EXPIRE', KEYS[1], ARGV[1]) " +
                    "return c",
            Long.class);

    /** 官方对同一消息的被动回复次数上限，留 1 个余量。 */
    private static final int MAX_SEQ = 5;
    /** 计数表上限，超过后清理旧条目，避免长期运行内存膨胀。 */
    private static final int MAX_ENTRIES = 10_000;

    private final Map<String, Entry> counters = new ConcurrentHashMap<>();
    private final StringRedisTemplate redis;
    private final boolean redisEnabled;
    private final MeterRegistry meterRegistry;
    private final AtomicLong lastRedisWarnAt = new AtomicLong();

    /** 兼容旧测试/无 Redis 场景。 */
    public OfficialReplySequencer() {
        this(null, false, null);
    }

    public OfficialReplySequencer(StringRedisTemplate redis, boolean redisEnabled) {
        this(redis, redisEnabled, null);
    }

    @Autowired
    public OfficialReplySequencer(StringRedisTemplate redis,
                                  @Value("${app.redis.enabled:true}") boolean redisEnabled,
                                  MeterRegistry meterRegistry) {
        this.redis = redis;
        this.redisEnabled = redisEnabled;
        this.meterRegistry = meterRegistry;
    }

    /** 取下一个可用 msg_seq（同一 source message 从 1 开始递增）。 */
    public int next(String groupOpenid, String sourceMessageId) {
        if (sourceMessageId == null || sourceMessageId.isBlank()) {
            // 主动消息没有 msg_id，seq 不参与去重
            return 1;
        }
        String key = (groupOpenid == null ? "" : groupOpenid) + ":" + sourceMessageId;
        long seq;
        if (redis != null && redisEnabled) {
            Timer.Sample sample = meterRegistry != null ? Timer.start(meterRegistry) : null;
            try {
                Long count = redis.execute(INCR_EXPIRE, List.of(KEY_PREFIX + key), String.valueOf(SEQ_TTL_SECONDS));
                if (count != null) {
                    seq = count;
                } else {
                    recordFallback();
                    warnRedis("Redis 官方回复取号返回空值，回退内存计数");
                    seq = nextInMemory(key);
                }
            } catch (Exception e) {
                recordFallback();
                warnRedis("Redis 官方回复取号失败，回退内存计数: " + e.getMessage());
                seq = nextInMemory(key);
            } finally {
                if (sample != null) {
                    sample.stop(meterRegistry.timer("qqai.redis.command",
                            "component", "official-seq", "op", "incr"));
                }
            }
        } else {
            seq = nextInMemory(key);
        }
        if (seq > MAX_SEQ) {
            log.warn("官方被动回复次数超限 group={} source={} seq={}", shortId(groupOpenid),
                    shortId(sourceMessageId), seq);
            throw new BizException(429, "该消息的被动回复次数已达上限（最多 " + MAX_SEQ + " 次），请等用户再次发言");
        }
        return (int) seq;
    }

    private long nextInMemory(String key) {
        if (counters.size() > MAX_ENTRIES) {
            purgeStale();
        }
        Entry entry = counters.computeIfAbsent(key, k -> new Entry());
        entry.lastUsedMs = System.currentTimeMillis();
        return entry.seq.incrementAndGet();
    }

    /** 测试用：清空计数（Redis 启用时同时删除 qqai:official:seq:*）。 */
    public void reset() {
        counters.clear();
        if (redis != null && redisEnabled) {
            try {
                Set<String> keys = redis.keys(KEY_PREFIX + "*");
                if (keys != null && !keys.isEmpty()) {
                    redis.delete(keys);
                }
            } catch (Exception e) {
                warnRedis("清空 Redis 官方回复序号失败: " + e.getMessage());
            }
        }
    }

    private void purgeStale() {
        long cutoff = System.currentTimeMillis() - 60 * 60 * 1000L;
        counters.entrySet().removeIf(e -> e.getValue().lastUsedMs < cutoff);
    }

    private static String shortId(String id) {
        if (id == null) return "";
        return id.length() <= 8 ? id : id.substring(0, 8);
    }

    private void warnRedis(String message) {
        long now = System.currentTimeMillis();
        long last = lastRedisWarnAt.get();
        if (now - last > 60_000L && lastRedisWarnAt.compareAndSet(last, now)) {
            log.warn(message);
        }
    }

    private void recordFallback() {
        if (meterRegistry != null) {
            meterRegistry.counter("qqai.redis.fallback", "component", "official-seq").increment();
        }
    }

    private static final class Entry {
        private final AtomicInteger seq = new AtomicInteger(0);
        private volatile long lastUsedMs = System.currentTimeMillis();
    }
}
