package com.qqai.kb;

import com.qqai.entity.Message;
import com.qqai.repository.MessageRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class KbNeighborhoodExpanderTest {

    private static final LocalDateTime T = LocalDateTime.of(2026, 12, 17, 20, 0);

    private KbProperties properties;
    private MessageRepository repository;
    private KbNeighborhoodExpander expander;

    @BeforeEach
    void setUp() {
        properties = new KbProperties();
        repository = mock(MessageRepository.class);
        expander = new KbNeighborhoodExpander(repository, properties);
    }

    private Message msg(long id, String content, LocalDateTime at) {
        Message m = new Message();
        m.setId(id);
        m.setGroupId("g1");
        m.setContent(content);
        m.setSendTime(at);
        m.setUserNickname("成员" + id);
        m.setUserQq("1000" + id);
        return m;
    }

    private KbSnippet anchor() {
        return new KbSnippet(10L, T, "锚点(QQ 100)", "锚点正文", 0.8);
    }

    @Test
    void expandsTwoValidNeighborsEachSideAndKeepsAnchorContract() {
        when(repository.findValidNeighborsBefore(eq("g1"), eq(T), eq(10L), any()))
                .thenReturn(List.of(msg(9, "前一条 [CQ:image,file=a]", T.minusMinutes(1)),
                        msg(8, "前两条", T.minusMinutes(2)), msg(7, "多取应忽略", T.minusMinutes(3))));
        when(repository.findValidNeighborsAfter(eq("g1"), eq(T), eq(10L), any()))
                .thenReturn(List.of(msg(11, "后一条", T.plusMinutes(1)),
                        msg(12, "后两条", T.plusMinutes(2)), msg(13, "多取应忽略", T.plusMinutes(3))));

        List<KbSnippet> out = expander.expand("g1", List.of(anchor()));

        assertEquals(1, out.size());
        KbSnippet expanded = out.get(0);
        assertEquals(10L, expanded.messageId());
        assertEquals("锚点正文", expanded.content());
        assertEquals(0.8, expanded.score());
        assertEquals(List.of(-2, -1, 1, 2), expanded.neighbors().stream().map(KbNeighbor::offset).toList());
        assertEquals("前两条", expanded.neighbors().get(0).content());
        assertEquals("前一条 [媒体]", expanded.neighbors().get(1).content());
        assertEquals("后一条", expanded.neighbors().get(2).content());
        assertEquals("后两条", expanded.neighbors().get(3).content());
        assertTrue(expanded.neighbors().get(2).sender().contains("成员11"));
    }

    @Test
    void strictTotalBudgetIsAllocatedNearestFirstAcrossBothDirections() {
        properties.getRetrieval().setNeighborMaxChars(20);
        properties.getRetrieval().setNeighborTotalChars(25);
        when(repository.findValidNeighborsBefore(eq("g1"), eq(T), eq(10L), any()))
                .thenReturn(List.of(msg(9, "前".repeat(30), T.minusSeconds(10)),
                        msg(8, "更前".repeat(20), T.minusSeconds(20))));
        when(repository.findValidNeighborsAfter(eq("g1"), eq(T), eq(10L), any()))
                .thenReturn(List.of(msg(11, "后".repeat(30), T.plusSeconds(10)),
                        msg(12, "更后".repeat(20), T.plusSeconds(20))));

        List<KbNeighbor> neighbors = expander.expand("g1", List.of(anchor())).get(0).neighbors();

        assertEquals(List.of(-1, 1), neighbors.stream().map(KbNeighbor::offset).toList(),
                "预算只够最近上下各一条，更远两条不注入");
        assertEquals(20, neighbors.get(0).content().length());
        assertTrue(neighbors.get(0).content().endsWith("…"));
        assertEquals(5, neighbors.get(1).content().length());
        assertEquals(25, neighbors.stream().mapToInt(n -> n.content().length()).sum(), "省略号也计入字符预算");
    }

    @Test
    void disabledOrNoAnchorTimeSkipsRepositoryAndPreservesAnchor() {
        KbSnippet original = anchor();
        properties.getRetrieval().setNeighborExpansionEnabled(false);
        assertEquals(original, expander.expand("g1", List.of(original)).get(0));
        verifyNoInteractions(repository);

        properties.getRetrieval().setNeighborExpansionEnabled(true);
        KbSnippet noTime = new KbSnippet(10L, null, "甲", "正文", 1.0);
        assertSame(noTime, expander.expand("g1", List.of(noTime)).get(0));
        verifyNoInteractions(repository);
    }

    @Test
    void repositoryFailureFallsBackToAnchorOnly() {
        when(repository.findValidNeighborsBefore(eq("g1"), eq(T), eq(10L), any()))
                .thenThrow(new RuntimeException("db offline"));
        KbSnippet out = expander.expand("g1", List.of(anchor())).get(0);
        assertEquals(10L, out.messageId());
        assertTrue(out.neighbors().isEmpty());
        verify(repository, never()).findValidNeighborsAfter(eq("g1"), eq(T), eq(10L), any());
    }

    @Test
    void flattenKeepsAnchorOrderFirstThenUniqueNeighborsAndAnchorWholes() {
        KbSnippet a = new KbSnippet(1L, T, "甲", "锚点A完整", 0.9, List.of(
                new KbNeighbor(2L, T.plusMinutes(1), "乙", "B作为邻域", 1),
                new KbNeighbor(3L, T.minusMinutes(1), "丙", "C邻域", -1)));
        KbSnippet b = new KbSnippet(2L, T.plusMinutes(1), "乙", "锚点B完整", 0.8, List.of(
                new KbNeighbor(4L, T.plusMinutes(2), "丁", "D邻域", 1),
                new KbNeighbor(1L, T, "甲", "A作为邻域", -1)));
        List<KbSnippet> flat = KbNeighborhoodExpander.flattenEvidence(List.of(a, b));

        assertEquals(List.of(1L, 2L, 3L, 4L), flat.stream().map(KbSnippet::messageId).toList(),
                "锚点先占稳定编号，邻域只追加一次");
        assertEquals("锚点B完整", flat.get(1).content(), "B 是锚点时保留完整正文，不能被邻域截断版本覆盖");
        assertTrue(flat.stream().allMatch(s -> s.neighbors().isEmpty()), "扁平化后不再嵌套，避免重复展开");
        assertFalse(flat.stream().anyMatch(s -> "A作为邻域".equals(s.content())));
    }

    @Test
    void scopedExpansionNeverUsesGroupWideNeighborQueries() {
        when(repository.findValidNeighborsBeforeBySelfQq(eq("g1"), eq("3649735451"), eq(T), eq(10L), any()))
                .thenReturn(List.of(msg(9, "同账号前一条", T.minusMinutes(1))));
        when(repository.findValidNeighborsAfterBySelfQq(eq("g1"), eq("3649735451"), eq(T), eq(10L), any()))
                .thenReturn(List.of(msg(11, "同账号后一条", T.plusMinutes(1))));

        KbSnippet out = expander.expand("g1", "3649735451", List.of(anchor())).get(0);

        assertEquals(List.of(9L, 11L),
                out.neighbors().stream().map(KbNeighbor::messageId).toList());
        verify(repository, never()).findValidNeighborsBefore(eq("g1"), eq(T), eq(10L), any());
        verify(repository, never()).findValidNeighborsAfter(eq("g1"), eq(T), eq(10L), any());
    }
}
