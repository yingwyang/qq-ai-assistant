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
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class KbSearchServiceVectorPathTest {

    @Test
    void qdrantHitsAreFusedWithKeywordCandidates() {
        Fixture f = new Fixture();
        when(f.qdrant.available()).thenReturn(true);
        when(f.qdrant.search("g", "qq", new float[]{1f, 0f}, 20, 0.3))
                .thenReturn(List.of(new KbVectorHit(1L, "qdrant slice", 0.95)));
        when(f.messageRepository.findAllById(anyList()))
                .thenReturn(List.of(message(1L, "qdrant fallback text")));

        List<KbSnippet> result = f.service.search("g", "qq", "查询", 1);

        assertEquals(1, result.size());
        assertEquals("qdrant slice", result.get(0).content());
        verify(f.qdrant).search(anyString(), anyString(), any(float[].class), anyInt(), anyDouble());
    }

    @Test
    void qdrantUnavailableFallsBackToKeywordOnly() {
        Fixture f = new Fixture();
        when(f.qdrant.available()).thenReturn(false);
        Message keyword = message(3L, "查询 命中的关键词内容");
        when(f.messageService.searchMessages(anyString(), anyString(), any(), anyString(), anyInt()))
                .thenReturn(List.of(keyword));

        List<KbSnippet> result = f.service.search("g", "qq", "查询", 5);

        assertEquals(1, result.size());
        assertEquals(3L, result.get(0).messageId());
    }

    @Test
    void qdrantFailureFallsBackToKeywordOnly() {
        Fixture f = new Fixture();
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
    void foreignAccountHitIsRejectedBeforeResultIsReturned() {
        Fixture f = new Fixture();
        when(f.qdrant.available()).thenReturn(true);
        when(f.qdrant.search("g", "qq", new float[]{1f, 0f}, 20, 0.3))
                .thenReturn(List.of(new KbVectorHit(9L, "foreign", 0.99)));
        Message foreign = message(9L, "foreign");
        foreign.setSelfQq("other-qq");
        when(f.messageRepository.findAllById(anyList())).thenReturn(List.of(foreign));

        List<KbSnippet> result = f.service.search("g", "qq", "查询", 1);

        assertEquals(0, result.size());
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
        final QdrantKbVectorStore qdrant = mock(QdrantKbVectorStore.class);
        final KbSearchService service;

        Fixture() {
            properties.setEnabled(true);
            properties.getRetrieval().setMinScore(0.0);
            properties.getQdrant().setEnabled(true);
            KbEmbeddingClient embeddingClient = mock(KbEmbeddingClient.class);
            when(embeddingClient.embedOne(anyString())).thenReturn(new float[]{1f, 0f});
            service = new KbSearchService(messageService, properties, embeddingClient,
                    messageRepository, qdrant);
        }
    }
}
