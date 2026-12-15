package com.qqai.service;

import com.qqai.entity.AiReplyTurn;
import com.qqai.repository.AiReplyTurnRepository;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.Pageable;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class AiReplyMemoryServiceTest {

    private AiReplyMemoryService service(AiReplyTurnRepository repo) {
        AiReplyMemoryService s = new AiReplyMemoryService();
        ReflectionTestUtils.setField(s, "repository", repo);
        ReflectionTestUtils.setField(s, "enabled", true);
        ReflectionTestUtils.setField(s, "maxTurns", 6);
        ReflectionTestUtils.setField(s, "maxChars", 1200);
        ReflectionTestUtils.setField(s, "keepPerScope", 2);
        return s;
    }

    private AiReplyTurn turn(long id, String q, String a) {
        AiReplyTurn turn = new AiReplyTurn("PRIVATE", "private_1", "1", q, a, LocalDateTime.now());
        turn.setId(id);
        return turn;
    }

    @Test
    void disabledReturnsEmptyAndSkipsWrite() {
        AiReplyMemoryService s = service(mock(AiReplyTurnRepository.class));
        ReflectionTestUtils.setField(s, "enabled", false);

        assertFalse(s.isEnabled());
        assertEquals("", s.render("PRIVATE", "private_1"));
        s.record("PRIVATE", "private_1", "1", "在吗", "在");
        verifyNoInteractions((AiReplyTurnRepository) ReflectionTestUtils.getField(s, "repository"));
    }

    @Test
    void renderPutsOldestFirstAndKeepsHeading() {
        AiReplyTurnRepository repo = mock(AiReplyTurnRepository.class);
        AiReplyTurn older = turn(1, "第一问", "第一答");
        AiReplyTurn newer = turn(2, "第二问", "第二答");
        when(repo.findByScopeTypeAndScopeIdOrderByIdDesc(eq("PRIVATE"), eq("private_1"), any(Pageable.class)))
                .thenReturn(List.of(newer, older));

        String text = service(repo).render("PRIVATE", "private_1");

        assertTrue(text.contains("最近的 AI 对话"));
        assertTrue(text.indexOf("第一问") < text.indexOf("第二问"), "旧的一轮应排在新的一轮之前");
        assertTrue(text.contains("第二答"));
    }

    @Test
    void renderStopsAtCharBudget() {
        AiReplyTurnRepository repo = mock(AiReplyTurnRepository.class);
        when(repo.findByScopeTypeAndScopeIdOrderByIdDesc(anyString(), anyString(), any(Pageable.class)))
                .thenReturn(List.of(turn(2, "第二问", "第二答"), turn(1, "第一问", "第一答")));
        AiReplyMemoryService s = service(repo);
        ReflectionTestUtils.setField(s, "maxChars", 10);

        String text = s.render("PRIVATE", "private_1");

        assertTrue(text.contains("第二问"), "最新一轮即使超预算也要保留（截断）");
        assertFalse(text.contains("第一问"));
    }

    @Test
    void recordSavesAndTrimsBeyondKeep() {
        AiReplyTurnRepository repo = mock(AiReplyTurnRepository.class);
        AiReplyTurn excess = turn(5, "旧问", "旧答");
        when(repo.findByScopeTypeAndScopeIdOrderByIdDesc(eq("PRIVATE"), eq("private_1"), any(Pageable.class)))
                .thenReturn(List.of(excess));

        service(repo).record("PRIVATE", "private_1", "1", "新问", "新答");

        verify(repo).save(any(AiReplyTurn.class));
        verify(repo).deleteByScopeTypeAndScopeIdAndIdLessThanEqual("PRIVATE", "private_1", 5L);
    }

    @Test
    void blankQuestionIsIgnored() {
        AiReplyTurnRepository repo = mock(AiReplyTurnRepository.class);
        service(repo).record("PRIVATE", "private_1", "1", "  ", "答");
        verify(repo, never()).save(any());
    }
}
