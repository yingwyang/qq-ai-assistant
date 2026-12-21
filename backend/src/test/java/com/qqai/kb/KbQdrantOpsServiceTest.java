package com.qqai.kb;

import com.qqai.repository.KbVectorSyncRepository;
import com.qqai.repository.MessageEmbeddingRepository;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

import java.util.Collection;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class KbQdrantOpsServiceTest {

    @Test
    void healthyWhenCapacityDriftIsWithinThreshold() {
        KbProperties properties = properties();
        MessageEmbeddingRepository embeddings = mock(MessageEmbeddingRepository.class);
        KbVectorSyncRepository sync = mock(KbVectorSyncRepository.class);
        QdrantKbVectorStore qdrant = mock(QdrantKbVectorStore.class);
        when(embeddings.countByModelAndDim(properties.getEmbedding().getModel(), properties.getEmbedding().getDim()))
                .thenReturn(100L);
        when(qdrant.available()).thenReturn(true);
        when(qdrant.pointCount()).thenReturn(110L);
        when(sync.countByStatusIn(any(Collection.class))).thenReturn(3L, 1L);

        KbQdrantOpsService service = new KbQdrantOpsService(embeddings, sync, qdrant, properties,
                new SimpleMeterRegistry());
        Map<String, Object> status = service.runReconcile();

        assertEquals(100L, status.get("mysqlCount"));
        assertEquals(110L, status.get("qdrantCount"));
        assertEquals(10L, status.get("drift"));
        assertEquals(true, status.get("healthy"));
    }

    @Test
    void unhealthyWhenDriftExceedsThreshold() {
        KbProperties properties = properties();
        properties.getQdrant().setDriftWarnThreshold(20);
        MessageEmbeddingRepository embeddings = mock(MessageEmbeddingRepository.class);
        KbVectorSyncRepository sync = mock(KbVectorSyncRepository.class);
        QdrantKbVectorStore qdrant = mock(QdrantKbVectorStore.class);
        when(embeddings.countByModelAndDim(any(), any(Integer.class))).thenReturn(100L);
        when(qdrant.available()).thenReturn(true);
        when(qdrant.pointCount()).thenReturn(300L);
        when(sync.countByStatusIn(any(Collection.class))).thenReturn(0L);

        KbQdrantOpsService service = new KbQdrantOpsService(embeddings, sync, qdrant, properties,
                new SimpleMeterRegistry());
        Map<String, Object> status = service.runReconcile();

        assertEquals(200L, status.get("drift"));
        assertEquals(false, status.get("healthy"));
        assertEquals("count drift exceeds threshold", status.get("lastError"));
    }

    private static KbProperties properties() {
        KbProperties properties = new KbProperties();
        properties.getQdrant().setEnabled(true);
        properties.getQdrant().setDriftWarnThreshold(20);
        return properties;
    }
}
