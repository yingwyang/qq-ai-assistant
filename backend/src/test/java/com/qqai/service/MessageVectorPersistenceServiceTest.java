package com.qqai.service;

import com.qqai.entity.Message;
import com.qqai.kb.KbVectorSyncService;
import com.qqai.repository.MessageRepository;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class MessageVectorPersistenceServiceTest {

    @Test
    void messageAndOutboxAreWrittenThroughOneServiceCall() {
        MessageRepository repository = mock(MessageRepository.class);
        KbVectorSyncService syncService = mock(KbVectorSyncService.class);
        MessageVectorPersistenceService service = new MessageVectorPersistenceService(repository, syncService);
        Message message = new Message();
        message.setId(42L);
        when(repository.save(message)).thenReturn(message);

        Message saved = service.saveAndEnqueue(message);

        assertSame(message, saved);
        verify(syncService).enqueueUpsert(42L);
    }
}
