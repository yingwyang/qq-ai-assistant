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
        when(repository.deleteStaleBatch(2)).thenReturn(2, 1);

        KbVectorHealthService service = new KbVectorHealthService(repository, properties, cache);
        Map<String, Object> result = service.cleanupNow();

        assertEquals(3, result.get("deleted"));
        assertEquals(2, result.get("batches"));
        assertEquals(true, result.get("completed"));
        verify(repository, times(2)).deleteStaleBatch(2);
        verify(cache).invalidateAll();
    }

    @Test
    void cleanupStopsWhenNoRowsRemain() {
        MessageEmbeddingRepository repository = mock(MessageEmbeddingRepository.class);
        KbVectorCache cache = mock(KbVectorCache.class);
        KbProperties properties = new KbProperties();
        when(repository.deleteStaleBatch(500)).thenReturn(0);

        KbVectorHealthService service = new KbVectorHealthService(repository, properties, cache);
        Map<String, Object> result = service.cleanupNow();

        assertEquals(0, result.get("deleted"));
        assertEquals(1, result.get("batches"));
        assertEquals(true, result.get("completed"));
        verify(repository).deleteStaleBatch(500);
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

        KbVectorHealthService service = new KbVectorHealthService(repository, properties, mock(KbVectorCache.class));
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
