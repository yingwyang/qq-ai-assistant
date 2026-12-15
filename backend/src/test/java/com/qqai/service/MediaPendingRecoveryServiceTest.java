package com.qqai.service;

import com.qqai.dto.webhook.MediaTaskPayload;
import com.qqai.entity.Message;
import com.qqai.repository.MessageRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.Pageable;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class MediaPendingRecoveryServiceTest {

    @Mock
    private MessageRepository messageRepository;
    @Mock
    private MessageQueueService messageQueueService;
    @Mock
    private MessageBroadcastService messageBroadcastService;
    @Mock
    private MediaDownloadService mediaDownloadService;

    private MediaPendingRecoveryService service;

    @BeforeEach
    void setUp() {
        service = new MediaPendingRecoveryService(
                messageRepository, messageQueueService, messageBroadcastService, mediaDownloadService,
                true, 900, 6, 200, 3);
    }

    private Message pending(long id, String content, Message.MessageType type, LocalDateTime createdAt) {
        Message m = new Message();
        m.setId(id);
        m.setGroupId("10001");
        m.setContent(content);
        m.setMessageType(type);
        m.setMediaPending(true);
        m.setCreatedAt(createdAt);
        return m;
    }

    @Test
    void recentPendingImageIsRequeuedWithOriginalCqFields() {
        String content = "[CQ:image,file=ABC.jpg,url=https://example.test/a.jpg?x=1]";
        Message row = pending(42L, content, Message.MessageType.IMAGE, LocalDateTime.now().minusMinutes(20));
        when(messageRepository.findPendingMediaBefore(any(), any(Pageable.class)))
                .thenReturn(List.of(row), List.of());
        when(mediaDownloadService.extractUrlFromCQ(content)).thenReturn("https://example.test/a.jpg?x=1");
        when(mediaDownloadService.extractFileFromCQ(content)).thenReturn("ABC.jpg");

        Map<String, Object> result = service.recoverStuck();

        assertEquals(1, result.get("requeued"));
        assertEquals(0, result.get("expired"));
        assertTrue(row.isMediaPending());
        ArgumentCaptor<MediaTaskPayload> captor = ArgumentCaptor.forClass(MediaTaskPayload.class);
        verify(messageQueueService).sendMediaDownload(captor.capture());
        MediaTaskPayload payload = captor.getValue();
        assertEquals(42L, payload.getMessageId());
        assertEquals(content, payload.getRawMessage());
        assertEquals("10001", payload.getGroupId());
        assertEquals("images", payload.getMediaType());
        assertEquals(".jpg", payload.getExtension());
        assertEquals("ABC.jpg", payload.getFileId());
        assertEquals("https://example.test/a.jpg?x=1", payload.getUrl());
        assertTrue(payload.isTrustedSource());
        verify(messageBroadcastService, never()).broadcastMessageUpdate(any());
    }

    @Test
    void expiredVideoIsMarkedFailedAndBroadcast() {
        Message row = pending(43L, "[CQ:video,file=V.mp4,url=https://example.test/v.mp4]",
                Message.MessageType.VIDEO, LocalDateTime.now().minusHours(10));
        when(messageRepository.findPendingMediaBefore(any(), any(Pageable.class)))
                .thenReturn(List.of(row), List.of());
        when(messageRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        Map<String, Object> result = service.recoverStuck();

        assertEquals(1, result.get("expired"));
        assertEquals(0, result.get("requeued"));
        assertFalse(row.isMediaPending());
        assertEquals("[视频已过期]", row.getContent());
        verify(messageRepository).save(row);
        verify(messageBroadcastService).broadcastMessageUpdate(row);
        verifyNoInteractions(messageQueueService);
    }

    @Test
    void unparseablePendingContentIsClearedWithMediaPlaceholder() {
        Message row = pending(44L, "plain text without media", Message.MessageType.IMAGE, LocalDateTime.now().minusMinutes(30));
        when(messageRepository.findPendingMediaBefore(any(), any(Pageable.class)))
                .thenReturn(List.of(row), List.of());
        when(messageRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        Map<String, Object> result = service.recoverStuck();

        assertEquals(1, result.get("expired"));
        assertFalse(row.isMediaPending());
        assertEquals("[媒体已过期]", row.getContent());
        verifyNoInteractions(messageQueueService);
    }

    @Test
    void requeueFailureLeavesPendingForNextRound() {
        Message row = pending(45L, "[CQ:image,file=A.png,url=https://example.test/a.png]",
                Message.MessageType.IMAGE, LocalDateTime.now().minusMinutes(20));
        when(messageRepository.findPendingMediaBefore(any(), any(Pageable.class)))
                .thenReturn(List.of(row), List.of());
        when(mediaDownloadService.extractUrlFromCQ(anyString())).thenReturn("https://example.test/a.png");
        when(mediaDownloadService.extractFileFromCQ(anyString())).thenReturn("A.png");
        doThrow(new RuntimeException("broker down")).when(messageQueueService).sendMediaDownload(any());

        Map<String, Object> result = service.recoverStuck();

        assertEquals(1, result.get("failed"));
        assertEquals(0, result.get("requeued"));
        assertTrue(row.isMediaPending());
        verify(messageRepository, never()).save(any());
    }

    @Test
    void disabledRecoveryDoesNothing() {
        MediaPendingRecoveryService disabled = new MediaPendingRecoveryService(
                messageRepository, messageQueueService, messageBroadcastService, mediaDownloadService,
                false, 900, 6, 200, 3);
        disabled.scheduledRecovery();
        verifyNoInteractions(messageRepository, messageQueueService, messageBroadcastService, mediaDownloadService);
    }

    private static String anyString() {
        return org.mockito.ArgumentMatchers.anyString();
    }
}
