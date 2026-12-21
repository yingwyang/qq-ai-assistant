package com.qqai.kb;

import com.qqai.entity.Message;
import com.qqai.repository.MessageRepository;
import com.qqai.service.MessageService;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class KbSearchServiceTest {

    private final KbProperties properties = new KbProperties();

    @Test
    void mergesTermHitsAndRanksByRelevance() {
        MessageService messageService = mock(MessageService.class);
        Message deploy = message(1L, "部署走 Docker，方案已定", LocalDateTime.now().minusDays(1));
        Message noise = message(2L, "今天中午吃什么", LocalDateTime.now());

        when(messageService.searchMessages(eq("123"), eq("10001"), isNull(), eq("部署"), anyInt()))
                .thenReturn(List.of(deploy));
        when(messageService.searchMessages(eq("123"), eq("10001"), isNull(), eq("方案"), anyInt()))
                .thenReturn(List.of(deploy, noise));

        KbSearchService service = service(messageService, mock(KbEmbeddingClient.class), mock(MessageRepository.class));
        List<KbSnippet> snippets = service.search("123", "10001", "部署方案定了吗", 3);

        assertEquals(1, snippets.size(), "只有同时/多次命中部署与方案的消息应保留");
        assertEquals(1L, snippets.get(0).messageId());
        assertTrue(snippets.get(0).content().contains("Docker"));
    }

    @Test
    void disabledSwitchReturnsEmpty() {
        properties.setEnabled(false);
        KbSearchService service = service(mock(MessageService.class), mock(KbEmbeddingClient.class),
                mock(MessageRepository.class));

        assertTrue(service.search("123", "10001", "部署方案", 5).isEmpty());
    }

    @Test
    void blankGroupOrQueryReturnsEmpty() {
        KbSearchService service = service(mock(MessageService.class), mock(KbEmbeddingClient.class),
                mock(MessageRepository.class));

        assertTrue(service.search(null, "10001", "部署", 5).isEmpty());
        assertTrue(service.search("123", " ", " ", 5).isEmpty());
    }

    @Test
    void vectorPathUsesQdrantHitsWithinTheSelectedAccount() {
        properties.getQdrant().setEnabled(true);
        KbEmbeddingClient client = mock(KbEmbeddingClient.class);
        when(client.embedOne("部署")).thenReturn(new float[]{1f, 0f});
        QdrantKbVectorStore qdrant = mock(QdrantKbVectorStore.class);
        when(qdrant.available()).thenReturn(true);
        when(qdrant.search(eq("123"), eq("10001"), any(float[].class), anyInt(), anyDouble()))
                .thenReturn(List.of(new KbVectorHit(1L, "Qdrant 切片", 0.95)));
        MessageRepository messageRepository = mock(MessageRepository.class);
        when(messageRepository.findAllById(anyList()))
                .thenReturn(List.of(message(1L, "部署方案", LocalDateTime.now())));

        KbSearchService service = new KbSearchService(mock(MessageService.class), properties, client,
                messageRepository, qdrant);
        List<KbSnippet> snippets = service.search("123", "10001", "部署", 5);

        assertEquals(1, snippets.size());
        assertEquals("Qdrant 切片", snippets.get(0).content());
        verify(qdrant).search(eq("123"), eq("10001"), any(float[].class), anyInt(), anyDouble());
    }

    @Test
    void scopedKeywordSearchFiltersForeignAccountBeforeRanking() {
        MessageService messageService = mock(MessageService.class);
        Message foreign = message(90L, "部署方案属于另一个账号", LocalDateTime.now().minusMinutes(1));
        foreign.setSelfQq("2488130337");
        Message own = message(91L, "部署方案属于当前账号", LocalDateTime.now());
        own.setSelfQq("3649735451");
        when(messageService.searchMessages(eq("1082243522"), eq("3649735451"), isNull(), eq("部署"), anyInt()))
                .thenReturn(List.of(foreign, own));

        KbSearchService service = service(messageService, mock(KbEmbeddingClient.class), mock(MessageRepository.class));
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
        KbSearchService service = service(messageService, client, mock(MessageRepository.class));

        assertTrue(service.search("1082243522", null, "部署", 5).isEmpty());
        assertTrue(service.search("1082243522", "   ", "部署", 5).isEmpty());
        org.mockito.Mockito.verifyNoInteractions(messageService, client);
    }

    private KbSearchService service(MessageService messageService, KbEmbeddingClient client,
                                    MessageRepository messageRepository) {
        return new KbSearchService(messageService, properties, client, messageRepository,
                mock(QdrantKbVectorStore.class));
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
}
