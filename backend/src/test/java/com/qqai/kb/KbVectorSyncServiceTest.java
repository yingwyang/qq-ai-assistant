package com.qqai.kb;

import com.qqai.dto.kb.KbIndexPayload;
import com.qqai.entity.KbVectorSyncTask;
import com.qqai.repository.KbVectorSyncRepository;
import com.qqai.service.MessageQueueService;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class KbVectorSyncServiceTest {

    private final KbProperties properties = new KbProperties();

    @Test
    void newMessageCreatesPendingUpsertTask() {
        KbVectorSyncRepository repository = mock(KbVectorSyncRepository.class);
        KbVectorSyncService service = new KbVectorSyncService(repository, properties, mock(MessageQueueService.class));
        when(repository.enqueue(any(), any(), any(), any(), any(), any())).thenReturn(1);

        assertEquals(1, service.enqueueUpsert(10L));
        verify(repository).enqueue(eq(10L), eq("UPSERT"), eq("PENDING"),
                eq(properties.getEmbedding().getModel()), eq(null), any(LocalDateTime.class));
    }

    @Test
    void deleteTaskIsPersistedEvenWhenKnowledgeBaseIsDisabled() {
        properties.setEnabled(false);
        KbVectorSyncRepository repository = mock(KbVectorSyncRepository.class);
        KbVectorSyncService service = new KbVectorSyncService(repository, properties, mock(MessageQueueService.class));
        when(repository.enqueue(any(), any(), any(), any(), any(), any())).thenReturn(1);

        assertEquals(1, service.enqueueDelete(11L));
        verify(repository).enqueue(eq(11L), eq("DELETE"), eq("DELETE_PENDING"),
                eq(properties.getEmbedding().getModel()), eq(null), any(LocalDateTime.class));
    }

    @Test
    void relayClaimsDueTaskAndSendsQueuePayload() {
        KbVectorSyncRepository repository = mock(KbVectorSyncRepository.class);
        MessageQueueService queue = mock(MessageQueueService.class);
        KbVectorSyncService service = new KbVectorSyncService(repository, properties, queue);
        KbVectorSyncTask task = task(1L, 20L, KbVectorSyncTask.Operation.UPSERT, KbVectorSyncTask.Status.PENDING);
        when(repository.findTop100ByStatusInAndNextRetryAtLessThanEqualOrderByIdAsc(anyCollection(), any()))
                .thenReturn(List.of(task));
        when(repository.claim(eq(1L), anyCollection(), eq(KbVectorSyncTask.Status.PROCESSING), any()))
                .thenReturn(1);

        assertEquals(1, service.relayDueTasks());
        ArgumentCaptor<KbIndexPayload> captor = ArgumentCaptor.forClass(KbIndexPayload.class);
        verify(queue).sendKbIndex(captor.capture());
        assertEquals(20L, captor.getValue().getMessageId());
    }

    @Test
    void queueFailureMarksTaskFailedForBackoff() {
        KbVectorSyncRepository repository = mock(KbVectorSyncRepository.class);
        MessageQueueService queue = mock(MessageQueueService.class);
        KbVectorSyncService service = new KbVectorSyncService(repository, properties, queue);
        KbVectorSyncTask task = task(2L, 21L, KbVectorSyncTask.Operation.UPSERT, KbVectorSyncTask.Status.PENDING);
        when(repository.findTop100ByStatusInAndNextRetryAtLessThanEqualOrderByIdAsc(anyCollection(), any()))
                .thenReturn(List.of(task));
        when(repository.claim(eq(2L), anyCollection(), eq(KbVectorSyncTask.Status.PROCESSING), any()))
                .thenReturn(1);
        when(repository.findByMessageId(21L)).thenReturn(Optional.of(task));
        org.mockito.Mockito.doThrow(new IllegalStateException("mq down")).when(queue).sendKbIndex(any());

        assertEquals(0, service.relayDueTasks());
        verify(repository).markFailed(eq(21L), eq(KbVectorSyncTask.Status.FAILED), any(), any(), any());
    }

    @Test
    void completionUsesDeleteStatusForDeleteTask() {
        KbVectorSyncRepository repository = mock(KbVectorSyncRepository.class);
        KbVectorSyncService service = new KbVectorSyncService(repository, properties, mock(MessageQueueService.class));
        KbVectorSyncTask task = task(3L, 22L, KbVectorSyncTask.Operation.DELETE, KbVectorSyncTask.Status.PROCESSING);
        when(repository.findByMessageId(22L)).thenReturn(Optional.of(task));

        service.complete(22L, "skipped");

        verify(repository).markCompleted(eq(22L), eq(KbVectorSyncTask.Status.DELETED), any());
    }

    @Test
    void completionMarksUpsertIndexed() {
        KbVectorSyncRepository repository = mock(KbVectorSyncRepository.class);
        KbVectorSyncService service = new KbVectorSyncService(repository, properties, mock(MessageQueueService.class));
        KbVectorSyncTask task = task(4L, 23L, KbVectorSyncTask.Operation.UPSERT, KbVectorSyncTask.Status.PROCESSING);
        when(repository.findByMessageId(23L)).thenReturn(Optional.of(task));

        service.complete(23L, "indexed:1");

        verify(repository).markCompleted(eq(23L), eq(KbVectorSyncTask.Status.INDEXED), any());
    }

    @Test
    void unknownTaskCompletionDoesNotWrite() {
        KbVectorSyncRepository repository = mock(KbVectorSyncRepository.class);
        KbVectorSyncService service = new KbVectorSyncService(repository, properties, mock(MessageQueueService.class));
        when(repository.findByMessageId(99L)).thenReturn(Optional.empty());

        service.complete(99L, "skipped");

        verify(repository, never()).markCompleted(any(), any(), any());
    }

    private static KbVectorSyncTask task(long id, long messageId,
                                         KbVectorSyncTask.Operation operation,
                                         KbVectorSyncTask.Status status) {
        KbVectorSyncTask task = new KbVectorSyncTask();
        ReflectionTestUtils.setField(task, "id", id);
        task.setMessageId(messageId);
        task.setOperation(operation);
        task.setStatus(status);
        task.setAttempts(0);
        task.setNextRetryAt(LocalDateTime.now().minusSeconds(1));
        return task;
    }
}
