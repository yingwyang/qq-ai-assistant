package com.qqai.kb;

import com.qqai.repository.MessageEmbeddingRepository;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class KbVectorHealthServiceTest {

    @Test
    void cleanupUsesBatchesUntilShortAndInvalidatesCache() {
        MessageEmbeddingRepository repository = mock(MessageEmbeddingRepository.class);
        KbVectorCache cache = mock(KbVectorCache.class);
        KbProperties properties = new KbProperties();
        properties.getMaintenance().setBatchSize(2);
        properties.getMaintenance().setMaxBatches(5);
        when(repository.findStaleMessageIds(2)).thenReturn(List.of(1L, 2L), List.of(3L));
        when(repository.deleteStaleBatch(2)).thenReturn(2, 1);
        QdrantKbVectorStore qdrant = mock(QdrantKbVectorStore.class);

        KbVectorHealthService service = new KbVectorHealthService(repository, properties, cache, qdrant);
        Map<String, Object> result = service.cleanupNow();

        assertEquals(3, result.get("deleted"));
        assertEquals(2, result.get("batches"));
        assertEquals(true, result.get("completed"));
        verify(repository, times(2)).deleteStaleBatch(2);
        verify(cache).invalidateAll();
        verify(qdrant).deleteByMessageId(1L);
        verify(qdrant).deleteByMessageId(2L);
        verify(qdrant).deleteByMessageId(3L);
    }

    @Test
    void cleanupStopsWhenNoRowsRemain() {
        MessageEmbeddingRepository repository = mock(MessageEmbeddingRepository.class);
        KbVectorCache cache = mock(KbVectorCache.class);
        KbProperties properties = new KbProperties();
        when(repository.findStaleMessageIds(500)).thenReturn(List.of());

        KbVectorHealthService service = new KbVectorHealthService(repository, properties, cache,
                mock(QdrantKbVectorStore.class));
        Map<String, Object> result = service.cleanupNow();

        assertEquals(0, result.get("deleted"));
        assertEquals(1, result.get("batches"));
        assertEquals(true, result.get("completed"));
        verify(repository, org.mockito.Mockito.never()).deleteStaleBatch(500);
    }

    @Test
    @SuppressWarnings("unchecked")
    void healthReportsStaleBreakdownAndTopCapacity() {
        MessageEmbeddingRepository repository = mock(MessageEmbeddingRepository.class);
        KbProperties properties = new KbProperties();
        when(repository.staleBreakdown()).thenReturn(List.<Object[]>of(new Object[]{1L, 0L, 0L, 1L, 0L}));
        when(repository.countByModelNot(properties.getEmbedding().getModel())).thenReturn(0L);
        when(repository.countByDimNot(properties.getEmbedding().getDim())).thenReturn(0L);
        when(repository.count()).thenReturn(10L);
        when(repository.topGroups(10)).thenReturn(List.<Object[]>of(new Object[]{"g-1", 8L}));
        when(repository.topAccounts(10)).thenReturn(List.<Object[]>of(new Object[]{"10001", 7L}));
        when(repository.modelDistribution()).thenReturn(List.<Object[]>of(
                new Object[]{properties.getEmbedding().getModel(), properties.getEmbedding().getDim(), 10L}));

        KbVectorHealthService service = new KbVectorHealthService(repository, properties,
                mock(KbVectorCache.class), mock(QdrantKbVectorStore.class));
        Map<String, Object> health = service.refreshHealth();

        assertEquals(10L, health.get("total"));
        assertEquals(1L, health.get("stale"));
        assertEquals(false, health.get("clean"));
        Map<String, Object> breakdown = (Map<String, Object>) health.get("staleBreakdown");
        assertEquals(1L, breakdown.get("recalledMessage"));
        List<Map<String, Object>> groups = (List<Map<String, Object>>) health.get("topGroups");
        assertEquals("g-1", groups.get(0).get("groupId"));
        assertEquals(8L, groups.get(0).get("chunks"));
    }
}
