package com.qqai.kb;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

class KbVectorShadowMetricsTest {

    @Test
    void reportsTop1AndOverlapRatesWithoutQueryText() {
        KbVectorShadowMetrics metrics = new KbVectorShadowMetrics();
        metrics.compare(
                List.of(new KbVectorHit(1L, "a", 1.0), new KbVectorHit(2L, "b", 0.8)),
                List.of(new KbVectorHit(1L, "a", 1.0), new KbVectorHit(3L, "c", 0.7)),
                20);
        metrics.compare(
                List.of(new KbVectorHit(4L, "d", 1.0)),
                List.of(new KbVectorHit(5L, "e", 1.0)),
                20);

        Map<String, Object> snapshot = metrics.snapshot();
        assertEquals(2L, snapshot.get("comparisons"));
        assertEquals(1L, snapshot.get("sameTop1"));
        assertEquals(0.5, snapshot.get("sameTop1Rate"));
        assertEquals(0.5, snapshot.get("averageOverlap"));
        assertEquals(4L, snapshot.get("lastMysqlTop1"));
        assertEquals(5L, snapshot.get("lastQdrantTop1"));
    }
}
