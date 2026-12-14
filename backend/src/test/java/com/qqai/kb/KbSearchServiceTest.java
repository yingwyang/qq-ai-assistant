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
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class KbSearchServiceTest {

    private final KbProperties properties = new KbProperties();

    @Test
    void mergesTermHitsAndRanksByRelevance() {
        MessageService messageService = mock(MessageService.class);
        Message deploy = message(1L, "部署走 Docker，方案已定", LocalDateTime.now().minusDays(1));
        Message noise = message(2L, "今天中午吃什么", LocalDateTime.now());

        when(messageService.searchMessages(eq("123"), eq(null), eq("部署"), anyInt()))
                .thenReturn(List.of(deploy));
        when(messageService.searchMessages(eq("123"), eq(null), eq("方案"), anyInt()))
                .thenReturn(List.of(deploy, noise));

        KbSearchService service = new KbSearchService(messageService, properties, mock(KbEmbeddingClient.class), mock(com.qqai.repository.MessageEmbeddingRepository.class), mock(com.qqai.repository.MessageRepository.class));
        List<KbSnippet> snippets = service.search("123", "部署方案定了吗", 3);

        assertEquals(1, snippets.size(), "只有同时/多次命中部署与方案的消息应保留");
        assertEquals(1L, snippets.get(0).messageId());
        assertTrue(snippets.get(0).content().contains("Docker"));
    }

    @Test
    void disabledSwitchReturnsEmpty() {
        properties.setEnabled(false);
        KbSearchService service = new KbSearchService(mock(MessageService.class), properties, mock(KbEmbeddingClient.class), mock(com.qqai.repository.MessageEmbeddingRepository.class), mock(com.qqai.repository.MessageRepository.class));

        assertTrue(service.search("123", "部署方案", 5).isEmpty());
    }

    @Test
    void blankGroupOrQueryReturnsEmpty() {
        KbSearchService service = new KbSearchService(mock(MessageService.class), properties, mock(KbEmbeddingClient.class), mock(com.qqai.repository.MessageEmbeddingRepository.class), mock(com.qqai.repository.MessageRepository.class));

        assertTrue(service.search(null, "部署", 5).isEmpty());
        assertTrue(service.search("123", " ", 5).isEmpty());
    }

    private static Message message(Long id, String content, LocalDateTime time) {
        Message message = new Message();
        message.setId(id);
        message.setGroupId("123");
        message.setContent(content);
        message.setSendTime(time);
        message.setUserNickname("测试用户");
        message.setUserQq("10001");
        return message;
    }
}
