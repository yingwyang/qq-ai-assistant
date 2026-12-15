package com.qqai.kb;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class KbVectorCacheTest {

    private KbVectorCache cache(KbProperties props) {
        return new KbVectorCache(props);
    }

    private List<KbVectorCache.CachedVector> rows(long id) {
        return List.of(new KbVectorCache.CachedVector(id, "切片", new float[]{1f, 0f}));
    }

    @Test
    void cachesWithinTtlAndReloadsAfterInvalidate() {
        KbProperties props = new KbProperties();
        props.getRetrieval().setVectorCacheEnabled(true);
        props.getRetrieval().setVectorCacheTtlSeconds(300);
        KbVectorCache c = cache(props);
        AtomicInteger loads = new AtomicInteger();

        List<KbVectorCache.CachedVector> first = c.get("g1", () -> { loads.incrementAndGet(); return rows(1); });
        List<KbVectorCache.CachedVector> second = c.get("g1", () -> { loads.incrementAndGet(); return rows(2); });

        assertEquals(1, loads.get(), "TTL 内应命中缓存，不重复加载");
        assertEquals(1L, first.get(0).messageId());
        assertEquals(1L, second.get(0).messageId());

        c.invalidate("g1");
        List<KbVectorCache.CachedVector> third = c.get("g1", () -> { loads.incrementAndGet(); return rows(3); });
        assertEquals(2, loads.get());
        assertEquals(3L, third.get(0).messageId());
    }

    @Test
    void disabledCacheCallsLoaderEveryTime() {
        KbProperties props = new KbProperties();
        props.getRetrieval().setVectorCacheEnabled(false);
        KbVectorCache c = cache(props);
        AtomicInteger loads = new AtomicInteger();
        c.get("g1", () -> { loads.incrementAndGet(); return rows(1); });
        c.get("g1", () -> { loads.incrementAndGet(); return rows(1); });
        assertEquals(2, loads.get());
        assertEquals(0, c.cachedGroups());
    }

    @Test
    void evictsOldestGroupBeyondMax() {
        KbProperties props = new KbProperties();
        props.getRetrieval().setVectorCacheEnabled(true);
        props.getRetrieval().setVectorCacheMaxGroups(1);
        KbVectorCache c = cache(props);
        c.get("g1", () -> rows(1));
        c.get("g2", () -> rows(2));
        assertEquals(1, c.cachedGroups(), "超过上限时应淘汰最旧群");
    }

    @Test
    void ttlExpiryReloads() {
        KbProperties props = new KbProperties();
        props.getRetrieval().setVectorCacheEnabled(true);
        props.getRetrieval().setVectorCacheTtlSeconds(1);
        KbVectorCache c = cache(props);
        AtomicInteger loads = new AtomicInteger();
        c.get("g1", () -> { loads.incrementAndGet(); return rows(1); });
        c.get("g1", () -> { loads.incrementAndGet(); return rows(1); });
        assertEquals(1, loads.get());
        // 等到整秒边界之后，确保 TTL 判定过期
        try {
            Thread.sleep(1100);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        c.get("g1", () -> { loads.incrementAndGet(); return rows(1); });
        assertEquals(2, loads.get());
    }
}
