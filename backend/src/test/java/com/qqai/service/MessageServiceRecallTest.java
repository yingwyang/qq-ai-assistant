package com.qqai.service;

import com.qqai.entity.Message;
import com.qqai.kb.KbVectorSyncService;
import com.qqai.repository.MessageRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** 撤回同步：只打标记，不物理删除；找不到消息时静默返回。 */
class MessageServiceRecallTest {

    private MessageRepository repository;
    private KbVectorSyncService vectorSyncService;
    private MessageService service;

    @BeforeEach
    void setUp() {
        repository = mock(MessageRepository.class);
        vectorSyncService = mock(KbVectorSyncService.class);
        service = new MessageService();
        ReflectionTestUtils.setField(service, "messageRepository", repository);
        ReflectionTestUtils.setField(service, "kbVectorSyncService", vectorSyncService);
    }

    @Test
    void marksRecalledAndSaves() {
        Message m = new Message();
        m.setId(10L);
        m.setGroupId("1121567934");
        m.setMessageId("123");
        when(repository.findFirstByGroupIdAndMessageId("1121567934", "123")).thenReturn(Optional.of(m));

        Optional<Message> out = service.markRecalled("1121567934", "123");

        assertTrue(out.isPresent());
        assertTrue(out.get().isRecalled());
        assertNotNull(out.get().getRecalledAt());
        verify(repository).save(m);
        verify(vectorSyncService).enqueueDelete(10L);
    }

    @Test
    void isIdempotentForAlreadyRecalled() {
        Message m = new Message();
        m.setRecalled(true);
        when(repository.findFirstByGroupIdAndMessageId("g", "m")).thenReturn(Optional.of(m));

        service.markRecalled("g", "m");

        verify(repository, never()).save(any());
        verify(vectorSyncService, never()).enqueueDelete(any());
    }

    @Test
    void unknownMessageReturnsEmpty() {
        when(repository.findFirstByGroupIdAndMessageId("g", "m")).thenReturn(Optional.empty());
        assertTrue(service.markRecalled("g", "m").isEmpty());
        verify(repository, never()).save(any());
    }
}
