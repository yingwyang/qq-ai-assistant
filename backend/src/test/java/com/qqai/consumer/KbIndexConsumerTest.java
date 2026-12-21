package com.qqai.consumer;

import com.qqai.dto.kb.KbIndexPayload;
import com.qqai.kb.KbIndexService;
import com.qqai.kb.KbVectorSyncService;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class KbIndexConsumerTest {

    @Test
    void successfulConsumptionCompletesSyncTask() {
        KbIndexService indexService = mock(KbIndexService.class);
        KbVectorSyncService syncService = mock(KbVectorSyncService.class);
        KbIndexConsumer consumer = new KbIndexConsumer(indexService, syncService);
        when(indexService.indexMessage(7L)).thenReturn("indexed:1");

        consumer.consume(new KbIndexPayload(7L));

        verify(syncService).complete(7L, "indexed:1");
    }

    @Test
    void technicalFailureMarksTaskAndRethrowsForRabbitRetry() {
        KbIndexService indexService = mock(KbIndexService.class);
        KbVectorSyncService syncService = mock(KbVectorSyncService.class);
        KbIndexConsumer consumer = new KbIndexConsumer(indexService, syncService);
        when(indexService.indexMessage(8L)).thenThrow(new IllegalStateException("embedding down"));

        assertThrows(RuntimeException.class, () -> consumer.consume(new KbIndexPayload(8L)));

        verify(syncService).fail(8L, "embedding down");
    }
}
