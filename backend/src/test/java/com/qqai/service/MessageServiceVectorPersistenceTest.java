package com.qqai.service;

import com.qqai.entity.Message;
import com.qqai.repository.MessageRepository;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class MessageServiceVectorPersistenceTest {

    @Test
    void productionPathUsesTransactionalPersistenceAndSkipsDirectQueueSend() {
        MessageRepository repository = mock(MessageRepository.class);
        MessageBroadcastService broadcast = mock(MessageBroadcastService.class);
        MessageVectorPersistenceService persistence = mock(MessageVectorPersistenceService.class);
        com.qqai.service.MessageQueueService queue = mock(com.qqai.service.MessageQueueService.class);
        com.qqai.kb.KbIndexService kbIndex = mock(com.qqai.kb.KbIndexService.class);

        MessageService service = new MessageService();
        ReflectionTestUtils.setField(service, "messageRepository", repository);
        ReflectionTestUtils.setField(service, "messageBroadcastService", broadcast);
        ReflectionTestUtils.setField(service, "messageVectorPersistenceService", persistence);
        ReflectionTestUtils.setField(service, "messageQueueService", queue);
        ReflectionTestUtils.setField(service, "kbIndexService", kbIndex);
        when(kbIndex.isEnabled()).thenReturn(true);

        Message message = new Message();
        message.setMessageId("m-outbox");
        message.setGroupId("g-outbox");
        message.setUserQq("10001");
        message.setContent("hello");
        message.setId(100L);
        when(persistence.saveAndEnqueue(message)).thenReturn(message);

        service.saveMessage(message);

        verify(persistence).saveAndEnqueue(message);
        verify(repository, never()).save(any());
        verify(queue, never()).sendKbIndex(any());
        verify(broadcast).broadcastNewMessage(message);
    }
}
