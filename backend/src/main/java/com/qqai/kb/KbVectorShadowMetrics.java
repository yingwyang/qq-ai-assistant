package com.qqai.kb;

import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

/** Qdrant 影子查询的内存统计，不记录查询文本或消息正文。 */
@Service
public class KbVectorShadowMetrics {

    private final AtomicLong comparisons = new AtomicLong();
    private final AtomicLong sameTop1 = new AtomicLong();
    private final AtomicLong sameTopK = new AtomicLong();
    private final AtomicLong overlapHits = new AtomicLong();
    private final AtomicLong mysqlEmpty = new AtomicLong();
    private final AtomicLong qdrantEmpty = new AtomicLong();
    private volatile Instant lastComparedAt;
    private volatile Long lastMysqlTop1;
    private volatile Long lastQdrantTop1;

    public void compare(List<KbVectorHit> mysql, List<KbVectorHit> qdrant, int topK) {
        List<Long> a = ids(mysql, topK);
        List<Long> b = ids(qdrant, topK);
        comparisons.incrementAndGet();
        if (a.isEmpty()) mysqlEmpty.incrementAndGet();
        if (b.isEmpty()) qdrantEmpty.incrementAndGet();
        if (!a.isEmpty() && !b.isEmpty() && a.get(0).equals(b.get(0))) sameTop1.incrementAndGet();
        if (!a.isEmpty() && a.equals(b)) sameTopK.incrementAndGet();
        Set<Long> intersection = new LinkedHashSet<>(a);
        intersection.retainAll(new LinkedHashSet<>(b));
        overlapHits.addAndGet(intersection.size());
        lastComparedAt = Instant.now();
        lastMysqlTop1 = a.isEmpty() ? null : a.get(0);
        lastQdrantTop1 = b.isEmpty() ? null : b.get(0);
    }

    public Map<String, Object> snapshot() {
        long count = comparisons.get();
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("comparisons", count);
        data.put("sameTop1", sameTop1.get());
        data.put("sameTopK", sameTopK.get());
        data.put("sameTop1Rate", count == 0 ? null : round((double) sameTop1.get() / count));
        data.put("sameTopKRate", count == 0 ? null : round((double) sameTopK.get() / count));
        data.put("averageOverlap", count == 0 ? null : round((double) overlapHits.get() / count));
        data.put("mysqlEmpty", mysqlEmpty.get());
        data.put("qdrantEmpty", qdrantEmpty.get());
        data.put("lastComparedAt", lastComparedAt == null ? null : lastComparedAt.toString());
        data.put("lastMysqlTop1", lastMysqlTop1);
        data.put("lastQdrantTop1", lastQdrantTop1);
        return data;
    }

    private static List<Long> ids(List<KbVectorHit> hits, int topK) {
        if (hits == null || hits.isEmpty()) return List.of();
        LinkedHashSet<Long> unique = new LinkedHashSet<>();
        int limit = Math.max(1, topK);
        for (KbVectorHit hit : hits) {
            if (hit == null) continue;
            unique.add(hit.messageId());
            if (unique.size() >= limit) break;
        }
        return new ArrayList<>(unique);
    }

    private static double round(double value) {
        return Math.round(value * 10000.0) / 10000.0;
    }
}
