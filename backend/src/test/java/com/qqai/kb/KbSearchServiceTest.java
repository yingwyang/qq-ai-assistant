package com.qqai.kb;

import com.qqai.entity.Message;
import com.qqai.service.MessageService;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class KbSearchServiceTest {

    private final KbProperties properties = new KbProperties();

    @Test
    void evidenceRequiresLiveMessageInSameAccountAndGroup() {
        MessageService messages = mock(MessageService.class);
        KbSearchService search = new KbSearchService(messages, properties, null, null, null);
        Message m = message(1L, "原文".repeat(300), LocalDateTime.now());
        when(messages.getMessageById(1L)).thenReturn(java.util.Optional.of(m));
        assertEquals(m.getContent(), search.evidence("123", "10001", 1L).orElseThrow().content());
        assertTrue(search.evidence("123", "10002", 1L).isEmpty());
        assertTrue(search.evidence("456", "10001", 1L).isEmpty());
        m.setRecalled(true);
        assertTrue(search.evidence("123", "10001", 1L).isEmpty());
        m.setRecalled(false);
        m.setDeleted(true);
        assertTrue(search.evidence("123", "10001", 1L).isEmpty());
        m.setDeleted(false);
        m.setArchived(true);
        assertTrue(search.evidence("123", "10001", 1L).isEmpty());
    }

    @Test
    void mergesTermHitsAndRanksByRelevance() {
        MessageService messageService = mock(MessageService.class);
        Message deploy = message(1L, "部署走 Docker，方案已定", LocalDateTime.now().minusDays(1));
        Message noise = message(2L, "今天中午吃什么", LocalDateTime.now());

        when(messageService.searchMessages(eq("123"), eq("10001"), isNull(), eq("部署"), anyInt()))
                .thenReturn(List.of(deploy));
        when(messageService.searchMessages(eq("123"), eq("10001"), isNull(), eq("方案"), anyInt()))
                .thenReturn(List.of(deploy, noise));

        KbSearchService service = new KbSearchService(messageService, properties, mock(KbEmbeddingClient.class), mock(com.qqai.repository.MessageEmbeddingRepository.class), mock(com.qqai.repository.MessageRepository.class));
        List<KbSnippet> snippets = service.search("123", "10001", "部署方案定了吗", 3);

        assertEquals(1, snippets.size(), "只有同时/多次命中部署与方案的消息应保留");
        assertEquals(1L, snippets.get(0).messageId());
        assertTrue(snippets.get(0).content().contains("Docker"));
    }

    @Test
    void disabledSwitchReturnsEmpty() {
        properties.setEnabled(false);
        KbSearchService service = new KbSearchService(mock(MessageService.class), properties, mock(KbEmbeddingClient.class), mock(com.qqai.repository.MessageEmbeddingRepository.class), mock(com.qqai.repository.MessageRepository.class));

        assertTrue(service.search("123", "10001", "部署方案", 5).isEmpty());
    }

    @Test
    void blankGroupOrQueryReturnsEmpty() {
        KbSearchService service = new KbSearchService(mock(MessageService.class), properties, mock(KbEmbeddingClient.class), mock(com.qqai.repository.MessageEmbeddingRepository.class), mock(com.qqai.repository.MessageRepository.class));

        assertTrue(service.search(null, "10001", "部署", 5).isEmpty());
        assertTrue(service.search("123", " ", " ", 5).isEmpty());
    }

    private static Message message(Long id, String content, LocalDateTime time) {
        Message message = new Message();
        message.setId(id);
        message.setGroupId("123");
        message.setContent(content);
        message.setSendTime(time);
        message.setUserNickname("测试用户");
        message.setUserQq("10001");
        message.setSelfQq("10001");
        return message;
    }

    @Test
    void vectorPathUsesCacheInsteadOfReloadingRows() {
        KbVectorCache cache = mock(KbVectorCache.class);
        when(cache.get(eq("123"), org.mockito.ArgumentMatchers.any()))
                .thenReturn(List.of(new KbVectorCache.CachedVector(1L, "缓存切片", new float[]{1f, 0f})));
        KbEmbeddingClient client = mock(KbEmbeddingClient.class);
        when(client.embedOne("部署")).thenReturn(new float[]{1f, 0f});
        com.qqai.repository.MessageEmbeddingRepository embeddingRepository =
                mock(com.qqai.repository.MessageEmbeddingRepository.class);
        com.qqai.repository.MessageRepository messageRepository =
                mock(com.qqai.repository.MessageRepository.class);
        Message m = message(1L, "部署方案", LocalDateTime.now());
        when(messageRepository.findAllById(org.mockito.ArgumentMatchers.anyList())).thenReturn(List.of(m));
        when(messageRepository.findIdsByGroupIdAndSelfQq("123", "10001")).thenReturn(List.of(1L));

        KbSearchService service = new KbSearchService(mock(MessageService.class), properties,
                client, embeddingRepository, messageRepository, cache);
        List<KbSnippet> snippets = service.search("123", "10001", "部署", 5);

        assertTrue(snippets.stream().anyMatch(s -> "缓存切片".equals(s.content())),
                "应使用缓存里的向量与切片文本");
        org.mockito.Mockito.verify(embeddingRepository, org.mockito.Mockito.never())
                .findByGroupId(org.mockito.ArgumentMatchers.anyString());
    }

    @Test
    void scopedKeywordSearchFiltersForeignAccountBeforeRanking() {
        MessageService messageService = mock(MessageService.class);
        Message foreign = message(90L, "部署方案属于另一个账号", LocalDateTime.now().minusMinutes(1));
        foreign.setGroupId("1082243522");
        foreign.setSelfQq("2488130337");
        Message own = message(91L, "部署方案属于当前账号", LocalDateTime.now());
        own.setGroupId("1082243522");
        own.setSelfQq("3649735451");
        when(messageService.searchMessages(eq("1082243522"), eq("3649735451"), isNull(), eq("部署"), anyInt()))
                .thenReturn(List.of(foreign, own));

        KbSearchService service = new KbSearchService(messageService, properties,
                mock(KbEmbeddingClient.class), mock(com.qqai.repository.MessageEmbeddingRepository.class),
                mock(com.qqai.repository.MessageRepository.class));
        List<KbSnippet> snippets = service.search("1082243522", "3649735451", "部署", 5);

        assertEquals(1, snippets.size());
        assertEquals(91L, snippets.get(0).messageId());
        verify(messageService).searchMessages("1082243522", "3649735451", null, "部署",
                properties.getRetrieval().getRecallPerTerm());
    }

    @Test
    void missingReceiverFailsClosedWithoutTouchingMessagesOrVectors() {
        MessageService messageService = mock(MessageService.class);
        KbEmbeddingClient client = mock(KbEmbeddingClient.class);
        KbSearchService service = new KbSearchService(messageService, properties,
                client, mock(com.qqai.repository.MessageEmbeddingRepository.class),
                mock(com.qqai.repository.MessageRepository.class));

        assertTrue(service.search("1082243522", null, "部署", 5).isEmpty());
        assertTrue(service.search("1082243522", "   ", "部署", 5).isEmpty());
        org.mockito.Mockito.verifyNoInteractions(messageService, client);
    }

    @Test
    void scopedVectorSearchFiltersBeforeRecallLimitSoForeignHitsCannotDisplaceOwnHistory() {
        KbVectorCache cache = mock(KbVectorCache.class);
        when(cache.get(eq("1082243522"), org.mockito.ArgumentMatchers.any()))
                .thenReturn(List.of(
                        new KbVectorCache.CachedVector(90L, "另一个账号的向量", new float[]{1f, 0f}),
                        new KbVectorCache.CachedVector(91L, "当前账号的向量", new float[]{0.99f, 0.01f})));
        KbEmbeddingClient client = mock(KbEmbeddingClient.class);
        when(client.embedOne("部署")).thenReturn(new float[]{1f, 0f});
        com.qqai.repository.MessageEmbeddingRepository embeddingRepository =
                mock(com.qqai.repository.MessageEmbeddingRepository.class);
        com.qqai.repository.MessageRepository messageRepository =
                mock(com.qqai.repository.MessageRepository.class);
        Message own = message(91L, "部署", LocalDateTime.now());
        own.setGroupId("1082243522");
        own.setSelfQq("3649735451");
        when(messageRepository.findIdsByGroupIdAndSelfQq("1082243522", "3649735451"))
                .thenReturn(List.of(91L));
        when(messageRepository.findAllById(org.mockito.ArgumentMatchers.anyList())).thenReturn(List.of(own));

        KbSearchService service = new KbSearchService(mock(MessageService.class), properties,
                client, embeddingRepository, messageRepository, cache);
        List<KbSnippet> snippets = service.search("1082243522", "3649735451", "部署", 1);

        assertEquals(1, snippets.size());
        assertEquals(91L, snippets.get(0).messageId());
        verify(cache).get(eq("1082243522"), org.mockito.ArgumentMatchers.any());
    }
}
