package com.qqai.service;

import com.qqai.entity.Message;
import com.qqai.repository.MessageRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.Pageable;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** 历史音视频时长补：命中即写回，探测不到计入 failed 且不覆盖原值。 */
class MediaDurationBackfillTest {

    private MessageRepository repository;
    private MediaDurationService durationService;
    private MediaDurationBackfill backfill;

    @BeforeEach
    void setUp() {
        repository = mock(MessageRepository.class);
        durationService = mock(MediaDurationService.class);
        backfill = new MediaDurationBackfill(repository, durationService);
    }

    @Test
    void writesProbedDuration() {
        Message message = message(7L, "/images/voice/1/2026-12-06/a.mp3");
        when(repository.findMediaMessagesWithoutDuration(anyList(), any(Pageable.class)))
                .thenReturn(List.of(message));
        when(durationService.probeByContent("/images/voice/1/2026-12-06/a.mp3")).thenReturn(9);

        Map<String, Object> result = backfill.backfill();

        assertEquals(1, result.get("scanned"));
        assertEquals(1, result.get("updated"));
        assertEquals(0, result.get("failed"));
        assertEquals(false, result.get("remaining"));
        verify(repository).save(argThat(m -> Integer.valueOf(9).equals(m.getMediaDuration())));
    }

    @Test
    void leavesUnprobeableMessageUntouched() {
        Message message = message(8L, "/images/video/1/2026-12-06/a.mp4");
        when(repository.findMediaMessagesWithoutDuration(anyList(), any(Pageable.class)))
                .thenReturn(List.of(message));
        when(durationService.probeByContent(anyString())).thenReturn(null);

        Map<String, Object> result = backfill.backfill();

        assertEquals(1, result.get("failed"));
        assertEquals(0, result.get("updated"));
        assertNull(message.getMediaDuration());
        verify(repository, never()).save(any(Message.class));
    }

    @Test
    void continuesAfterProbeException() {
        Message bad = message(9L, "/images/video/1/a.mp4");
        Message good = message(10L, "/images/video/1/b.mp4");
        when(repository.findMediaMessagesWithoutDuration(anyList(), any(Pageable.class)))
                .thenReturn(List.of(bad, good));
        when(durationService.probeByContent("/images/video/1/a.mp4")).thenThrow(new RuntimeException("boom"));
        when(durationService.probeByContent("/images/video/1/b.mp4")).thenReturn(41);

        Map<String, Object> result = backfill.backfill();

        assertEquals(1, result.get("failed"));
        assertEquals(1, result.get("updated"));
        verify(repository, times(1)).save(any(Message.class));
    }

    @Test
    void emptyBatchFinishesImmediately() {
        when(repository.findMediaMessagesWithoutDuration(anyList(), any(Pageable.class))).thenReturn(List.of());

        Map<String, Object> result = backfill.backfill();

        assertEquals(0, result.get("scanned"));
        assertEquals(false, result.get("remaining"));
        verify(durationService, never()).probeByContent(anyString());
    }

    private Message message(Long id, String content) {
        Message message = new Message();
        message.setId(id);
        message.setMessageType(Message.MessageType.VOICE);
        message.setContent(content);
        return message;
    }
}
