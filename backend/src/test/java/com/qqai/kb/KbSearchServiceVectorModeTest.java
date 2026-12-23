package com.qqai.kb;

import com.qqai.entity.Message;
import com.qqai.repository.MessageRepository;
import com.qqai.service.MessageService;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class KbSearchServiceVectorModeTest {

    @Test
    void qdrantModeUsesQdrantHitsAndSkipsMysqlStore() {
        Fixture f = new Fixture(KbProperties.VectorMode.QDRANT);
        when(f.qdrant.available()).thenReturn(true);
        when(f.qdrant.search("g", "qq", new float[]{1f, 0f}, 20, 0.3))
                .thenReturn(List.of(new KbVectorHit(1L, "qdrant slice", 0.95)));
        Message message = message(1L, "qdrant fallback text");
        when(f.messageRepository.findAllById(anyList())).thenReturn(List.of(message));

        List<KbSnippet> result = f.service.search("g", "qq", "查询", 1);

        assertEquals(1, result.size());
        assertEquals("qdrant slice", result.get(0).content());
        verify(f.qdrant).search(anyString(), anyString(), any(float[].class), anyInt(), anyDouble());
        verify(f.mysql, never()).search(anyString(), anyString(), any(float[].class), anyInt(), anyDouble());
    }

    @Test
    void shadowModeReturnsMysqlButRecordsComparison() {
        Fixture f = new Fixture(KbProperties.VectorMode.SHADOW);
        when(f.qdrant.available()).thenReturn(true);
        when(f.mysql.search("g", "qq", new float[]{1f, 0f}, 20, 0.3))
                .thenReturn(List.of(new KbVectorHit(1L, "mysql slice", 0.91)));
        when(f.qdrant.search("g", "qq", new float[]{1f, 0f}, 20, 0.3))
                .thenReturn(List.of(new KbVectorHit(2L, "qdrant slice", 0.90)));
        Message first = message(1L, "mysql text");
        Message second = message(2L, "qdrant text");
        when(f.messageRepository.findAllById(anyList())).thenReturn(List.of(first, second));

        List<KbSnippet> result = f.service.search("g", "qq", "查询", 1);

        assertEquals(1L, result.get(0).messageId());
        assertEquals(1L, f.metrics.snapshot().get("comparisons"));
        verify(f.mysql).search(anyString(), anyString(), any(float[].class), anyInt(), anyDouble());
        verify(f.qdrant).search(anyString(), anyString(), any(float[].class), anyInt(), anyDouble());
    }

    @Test
    void qdrantFailureFallsBackToKeywordOnly() {
        Fixture f = new Fixture(KbProperties.VectorMode.QDRANT);
        when(f.qdrant.available()).thenReturn(true);
        when(f.qdrant.search(anyString(), anyString(), any(float[].class), anyInt(), anyDouble()))
                .thenThrow(new IllegalStateException("down"));
        Message keyword = message(3L, "查询 命中的关键词内容");
        when(f.messageService.searchMessages(anyString(), anyString(), any(), anyString(), anyInt()))
                .thenReturn(List.of(keyword));

        List<KbSnippet> result = f.service.search("g", "qq", "查询", 5);

        assertEquals(1, result.size());
        assertEquals(3L, result.get(0).messageId());
    }

    @Test
    void keywordFallbackExcludesUnavailableAndUnrelatedMessages() {
        Fixture f = new Fixture(KbProperties.VectorMode.QDRANT);
        Message recalled = message(1, "查询");
        recalled.setRecalled(true);
        Message archived = message(2, "查询");
        archived.setArchived(true);
        Message deleted = message(3, "查询");
        deleted.setDeleted(true);
        Message other = message(4, "查询");
        other.setGroupId("other");
        when(f.messageService.searchMessages(anyString(), anyString(), any(), anyString(), anyInt()))
                .thenReturn(List.of(recalled, archived, deleted, other, message(5, "查询")));
        assertEquals(List.of(5L), f.service.search("g", "qq", "查询", 5).stream().map(KbSnippet::messageId).toList());
    }

    @Test
    void hybridUsesEachMessageOnceAndIgnoresStaleOrLowScoringHits() {
        Fixture f = new Fixture(KbProperties.VectorMode.QDRANT);
        f.properties.getRetrieval().setMinScore(0.8);
        when(f.qdrant.available()).thenReturn(true);
        when(f.qdrant.search(anyString(), anyString(), any(float[].class), anyInt(), anyDouble()))
                .thenReturn(List.of(new KbVectorHit(1, "第一条", .97), new KbVectorHit(2, "", .95),
                        new KbVectorHit(2, "重复", .90), new KbVectorHit(3, "其他群", .86)));
        Message foreign = message(3, "其他群");
        foreign.setGroupId("other");
        Message noise = message(4, "无关");
        when(f.messageService.searchMessages(anyString(), anyString(), any(), anyString(), anyInt()))
                .thenReturn(List.of(noise));
        when(f.messageRepository.findAllById(anyList())).thenReturn(List.of(
                message(1, "查询"), message(2, "原消息"), foreign, noise));
        assertEquals(List.of("第一条", "原消息"),
                f.service.search("g", "qq", "查询", 5).stream().map(KbSnippet::content).toList());
    }

    private static Message message(long id, String content) {
        Message m = new Message();
        m.setId(id);
        m.setGroupId("g");
        m.setSelfQq("qq");
        m.setUserQq("u");
        m.setUserNickname("nick");
        m.setContent(content);
        m.setSendTime(LocalDateTime.now());
        return m;
    }

    private static final class Fixture {
        final KbProperties properties = new KbProperties();
        final MessageService messageService = mock(MessageService.class);
        final MessageRepository messageRepository = mock(MessageRepository.class);
        final MySqlKbVectorStore mysql = mock(MySqlKbVectorStore.class);
        final QdrantKbVectorStore qdrant = mock(QdrantKbVectorStore.class);
        final KbVectorShadowMetrics metrics = new KbVectorShadowMetrics();
        final KbSearchService service;

        Fixture(KbProperties.VectorMode mode) {
            properties.setEnabled(true);
            properties.getRetrieval().setMinScore(0.0);
            properties.getQdrant().setEnabled(true);
            properties.getQdrant().setMode(mode);
            KbEmbeddingClient embeddingClient = mock(KbEmbeddingClient.class);
            when(embeddingClient.embedOne(anyString())).thenReturn(new float[]{1f, 0f});
            service = new KbSearchService(messageService, properties, embeddingClient,
                    messageRepository, mysql, qdrant, metrics);
        }
    }
}
