package com.qqai.im.official;

import com.qqai.exception.BizException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 官方被动回复的 msg_seq 分配器。
 *
 * <p>官方要求同一 source message 的多次被动回复使用不同 msg_seq，否则会命中
 * 「消息被去重」(40054005)。文本回复、TTS 语音、重试都必须走这里取号。</p>
 *
 * <p>当前部署是单实例，所以用进程内计数；多实例部署需换成 Redis/DB 计数。</p>
 */
@Component
public class OfficialReplySequencer {

    private static final Logger log = LoggerFactory.getLogger(OfficialReplySequencer.class);

    /** 官方对同一消息的被动回复次数上限，留 1 个余量。 */
    private static final int MAX_SEQ = 5;
    /** 计数表上限，超过后清理旧条目，避免长期运行内存膨胀。 */
    private static final int MAX_ENTRIES = 10_000;

    private final Map<String, Entry> counters = new ConcurrentHashMap<>();

    /** 取下一个可用 msg_seq（同一 source message 从 1 开始递增）。 */
    public int next(String groupOpenid, String sourceMessageId) {
        if (sourceMessageId == null || sourceMessageId.isBlank()) {
            // 主动消息没有 msg_id，seq 不参与去重
            return 1;
        }
        String key = (groupOpenid == null ? "" : groupOpenid) + ":" + sourceMessageId;
        if (counters.size() > MAX_ENTRIES) {
            purgeStale();
        }
        Entry entry = counters.computeIfAbsent(key, k -> new Entry());
        int seq = entry.seq.incrementAndGet();
        entry.lastUsedMs = System.currentTimeMillis();
        if (seq > MAX_SEQ) {
            log.warn("官方被动回复次数超限 group={} source={} seq={}", shortId(groupOpenid),
                    shortId(sourceMessageId), seq);
            throw new BizException(429, "该消息的被动回复次数已达上限（最多 " + MAX_SEQ + " 次），请等用户再次发言");
        }
        return seq;
    }

    /** 测试用：清空计数。 */
    public void reset() {
        counters.clear();
    }

    private void purgeStale() {
        long cutoff = System.currentTimeMillis() - 60 * 60 * 1000L;
        counters.entrySet().removeIf(e -> e.getValue().lastUsedMs < cutoff);
    }

    private static String shortId(String id) {
        if (id == null) return "";
        return id.length() <= 8 ? id : id.substring(0, 8);
    }

    private static final class Entry {
        private final AtomicInteger seq = new AtomicInteger(0);
        private volatile long lastUsedMs = System.currentTimeMillis();
    }
}
