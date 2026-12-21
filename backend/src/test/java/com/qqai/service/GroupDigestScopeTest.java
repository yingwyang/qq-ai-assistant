package com.qqai.service;

import com.qqai.entity.GroupDigest;
import com.qqai.entity.Message;
import com.qqai.exception.BizException;
import com.qqai.kb.KbProperties;
import com.qqai.kb.KbSearchService;
import com.qqai.kb.KbSnippet;
import com.qqai.repository.GroupDigestRepository;
import com.qqai.repository.MessageRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class GroupDigestScopeTest {

    private GroupDigestService service;
    private MessageRepository messageRepository;
    private GroupDigestRepository digestRepository;
    private KbSearchService kb;

    @BeforeEach
    void setUp() {
        service = new GroupDigestService();
        messageRepository = mock(MessageRepository.class);
        digestRepository = mock(GroupDigestRepository.class);
        kb = mock(KbSearchService.class);
        ReflectionTestUtils.setField(service, "messageRepository", messageRepository);
        ReflectionTestUtils.setField(service, "groupDigestRepository", digestRepository);
        ReflectionTestUtils.setField(service, "kbSearchService", kb);
        ReflectionTestUtils.setField(service, "kbProperties", new KbProperties());
    }

    @Test
    void candidatesAndHistoryAreLoadedOnlyForRequestedReceiver() throws Exception {
        LocalDate day = LocalDate.of(2026, 12, 20);
        Message today = new Message();
        today.setId(1L);
        today.setGroupId("1082243522");
        today.setSelfQq("2488130337");
        today.setAiTags("部署");
        today.setContent("今天讨论部署方案");
        today.setSendTime(day.atTime(12, 0));
        when(messageRepository.findDigestCandidates(eq("1082243522"), eq("2488130337"),
                eq(Message.MessageType.TEXT), anyInt(), any(LocalDateTime.class), any(LocalDateTime.class)))
                .thenReturn(List.of(today));
        when(kb.search(eq("1082243522"), eq("2488130337"), any(String.class), eq(10)))
                .thenReturn(List.of(new KbSnippet(99L, day.minusDays(1).atTime(10, 0), "甲", "本账号的历史", 1.0)));

        List<Message> candidates = service.loadDailyMessages("1082243522", "2488130337", day);
        @SuppressWarnings("unchecked")
        List<KbSnippet> history = ReflectionTestUtils.invokeMethod(
                service, "historyForDigest", "1082243522", "2488130337", day, candidates);

        assertEquals(1, history.size());
        assertEquals(99L, history.get(0).messageId());
        verify(kb).search(eq("1082243522"), eq("2488130337"), any(String.class), eq(10));
    }

    @Test
    void cachedDailyDigestIsLookedUpByGroupDateAndReceiver() {
        LocalDate day = LocalDate.of(2026, 12, 20);
        GroupDigest existing = new GroupDigest();
        existing.setGroupId("1082243522");
        existing.setSelfQq("3649735451");
        existing.setDigestDate(day);
        when(digestRepository.findByGroupIdAndSelfQqAndDigestDate("1082243522", "3649735451", day))
                .thenReturn(Optional.of(existing));

        GroupDigest got = service.generateDailyDigest("1082243522", "3649735451", day, false, null);

        assertEquals("3649735451", got.getSelfQq());
        verify(digestRepository).findByGroupIdAndSelfQqAndDigestDate("1082243522", "3649735451", day);
    }

    @Test
    void missingReceiverCannotGenerateOrReadUnscopedDigest() {
        LocalDate day = LocalDate.of(2026, 12, 20);
        assertThrows(BizException.class, () -> service.generateDailyDigest("1082243522", " ", day, false, null));
        assertTrue(service.findLatest("1082243522", null).isEmpty());
        assertTrue(service.findHistory("1082243522", "", 10).isEmpty());
        assertTrue(service.findByDate("1082243522", null, day).isEmpty());
        assertTrue(service.loadDailyMessages("1082243522", null, day).isEmpty());
    }
}
