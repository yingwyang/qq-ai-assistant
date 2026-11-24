package com.qqai.service;

import com.qqai.entity.MessageReaction;
import com.qqai.repository.MessageReactionRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class MessageReactionServiceTest {

    private MessageReactionRepository repo;
    private MessageReactionService service;

    @BeforeEach
    void setUp() {
        repo = mock(MessageReactionRepository.class);
        service = new MessageReactionService(repo);
    }

    @Test
    void toggleSelfCreatesAggregateRow() {
        when(repo.findByMessageDbIdAndEmojiIdAndUserQq(1L, "128077", ""))
                .thenReturn(Optional.empty());
        service.toggleSelf(1L, "128077", "2488130337", true);
        verify(repo).save(argThat(r -> r.getMessageDbId() == 1L
                && "128077".equals(r.getEmojiId())
                && "".equals(r.getUserQq())
                && r.getCount() == 1));
    }

    @Test
    void toggleOffDeletesAggregateRow() {
        MessageReaction r = new MessageReaction();
        when(repo.findByMessageDbIdAndEmojiIdAndUserQq(1L, "128077", ""))
                .thenReturn(Optional.of(r));
        service.toggleSelf(1L, "128077", "q", false);
        verify(repo).delete(r);
        verify(repo, never()).save(any());
    }

    @Test
    void inboundCountOverridesAggregate() {
        when(repo.findByMessageDbIdAndEmojiIdAndUserQq(2L, "128514", "")).thenReturn(Optional.empty());
        service.applyInboundCount(2L, "128514", 3);
        verify(repo).save(argThat(r -> r.getCount() == 3 && "".equals(r.getUserQq())));
    }

    @Test
    void summarySumsSameEmoji() {
        MessageReaction a = new MessageReaction();
        a.setMessageDbId(5L); a.setEmojiId("128077"); a.setUserQq("u1"); a.setCount(1);
        MessageReaction b = new MessageReaction();
        b.setMessageDbId(5L); b.setEmojiId("128077"); b.setUserQq(""); b.setCount(2);
        when(repo.findByMessageDbIdIn(List.of(5L))).thenReturn(List.of(a, b));

        List<Map<String, Object>> out = service.summary(5L);
        assertEquals(1, out.size());
        assertEquals("128077", out.get(0).get("emojiId"));
        assertEquals(3, out.get(0).get("count"));
    }
}
