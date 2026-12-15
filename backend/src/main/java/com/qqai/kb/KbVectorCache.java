package com.qqai.kb;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/**
 * 群向量解析缓存。
 *
 * <p>向量以 JSON 文本存库；每次检索都全量读取并解析（2 万+ 条 × 512 维）是当前检索延迟的主要来源。
 * 这里按群缓存「消息 id + 切片文本 + float[]」的解析结果，TTL 内复用；索引写入/删除时由
 * {@link KbIndexService} 主动失效。缓存按群做 LRU，最多保留 {@code vector-cache-max-groups} 个群，
 * 防止内存随群数无限增长。</p>
 */
@Service
public class KbVectorCache {

    private static final Logger log = LoggerFactory.getLogger(KbVectorCache.class);

    /** 缓存的一行：一条消息切片及其向量。 */
    public record CachedVector(long messageId, String chunkText, float[] vector) {
    }

    private record Entry(long builtAtMs, List<CachedVector> rows) {
    }

    private final KbProperties properties;
    private final Map<String, Entry> cache = new ConcurrentHashMap<>();

    public KbVectorCache(KbProperties properties) {
        this.properties = properties;
    }

    /** 命中则返回缓存；未命中/过期则调用 loader 并缓存。关闭缓存时直接透传。 */
    public List<CachedVector> get(String groupId, Supplier<List<CachedVector>> loader) {
        KbProperties.Retrieval r = properties.getRetrieval();
        if (!r.isVectorCacheEnabled() || groupId == null || groupId.isBlank()) {
            return loader.get();
        }
        long now = System.currentTimeMillis();
        long ttlMs = Math.max(1, r.getVectorCacheTtlSeconds()) * 1000L;
        Entry entry = cache.get(groupId);
        if (entry != null && now - entry.builtAtMs() <= ttlMs) {
            return entry.rows();
        }
        List<CachedVector> rows = loader.get();
        cache.put(groupId, new Entry(now, rows));
        evictIfNeeded();
        return rows;
    }

    /** 某群的向量发生变化时调用。 */
    public void invalidate(String groupId) {
        if (groupId != null && !groupId.isBlank()) {
            cache.remove(groupId);
        }
    }

    /** 不知道群号的变更（如按消息 id 删除）或全量重建时调用。 */
    public void invalidateAll() {
        cache.clear();
    }

    public int cachedGroups() {
        return cache.size();
    }

    private void evictIfNeeded() {
        int max = Math.max(1, properties.getRetrieval().getVectorCacheMaxGroups());
        if (cache.size() <= max) {
            return;
        }
        synchronized (cache) {
            while (cache.size() > max) {
                String oldestKey = null;
                long oldestAt = Long.MAX_VALUE;
                for (Map.Entry<String, Entry> e : cache.entrySet()) {
                    if (e.getValue().builtAtMs() < oldestAt) {
                        oldestAt = e.getValue().builtAtMs();
                        oldestKey = e.getKey();
                    }
                }
                if (oldestKey == null) {
                    break;
                }
                cache.remove(oldestKey);
                log.debug("向量缓存淘汰群 {}（上限 {}）", oldestKey, max);
            }
        }
    }
}
