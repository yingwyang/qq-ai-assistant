package com.qqai.service;

import com.qqai.entity.Message;
import com.qqai.repository.MessageRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.Pageable;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 冷热边界：热表够一页就不查冷表；不够时补位并按同一游标序重排。 */
class MessageColdArchiveMergeTest {

    private MessageRepository repo;
    private MessageColdArchiveService cold;
    private MessageService service;

    @BeforeEach
    void setUp() {
        repo = mock(MessageRepository.class);
        cold = mock(MessageColdArchiveService.class);
        service = new MessageService();
        ReflectionTestUtils.setField(service, "messageRepository", repo);
        ReflectionTestUtils.setField(service, "coldArchiveService", cold);
    }

    private static Message msg(long id, long recvMs) {
        Message m = new Message();
        m.setId(id);
        m.setServerRecvMs(recvMs);
        return m;
    }

    @Test
    void hotPageIsEnoughSoColdIsNeverQueried() {
        when(repo.findBeforeCursor(eq("g"), any(), anyLong(), anyLong(), any(Pageable.class)))
                .thenReturn(List.of(msg(9, 900), msg(8, 800), msg(7, 700)));

        List<Message> out = service.getMessagesBefore("g", List.of("1"), 1000, 100, 2);

        assertEquals(3, out.size());
        verify(repo, never()).findBeforeCursorArchive(any(), any(), anyLong(), anyLong(), anyInt());
    }

    @Test
    void coldRowsFillRemainingSlotsAndAreSorted() {
        when(cold.isAvailable()).thenReturn(true);
        when(repo.findBeforeCursor(eq("g"), any(), anyLong(), anyLong(), any(Pageable.class)))
                .thenReturn(List.of(msg(5, 500)));
        when(repo.findBeforeCursorArchive("g", List.of("1"), 1000, 100, 2))
                .thenReturn(List.of(msg(2, 200), msg(3, 300)));

        List<Message> out = service.getMessagesBefore("g", List.of("1"), 1000, 100, 2);

        assertEquals(List.of(5L, 3L, 2L), out.stream().map(Message::getId).toList());
    }

    @Test
    void coldUnavailableFallsBackToHotOnly() {
        when(cold.isAvailable()).thenReturn(false);
        when(repo.findBeforeCursor(eq("g"), any(), anyLong(), anyLong(), any(Pageable.class)))
                .thenReturn(List.of(msg(5, 500)));

        List<Message> out = service.getMessagesBefore("g", List.of("1"), 1000, 100, 2);

        assertEquals(1, out.size());
        verify(repo, never()).findBeforeCursorArchive(any(), any(), anyLong(), anyLong(), anyInt());
    }
}
