package com.qqai.service;

import com.qqai.entity.Message;
import com.qqai.repository.MessageRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * saveMessage 幂等去重：QQ message_id 仅在群内唯一，
 * 同 (群, 消息ID) 冲突跳过；跨群相同 messageId 不视为重复（由调用方按群判重）。
 */
class MessageServiceDedupTest {

    @Mock
    private MessageRepository messageRepository;
    @Mock
    private MessageBroadcastService messageBroadcastService;

    @InjectMocks
    private MessageService messageService;

    @BeforeEach
    void setUp() {
        MockitoAnnotations.openMocks(this);
        when(messageRepository.save(any(Message.class))).thenAnswer(inv -> inv.getArgument(0));
    }

    private Message buildMsg(String messageId, String groupId) {
        Message m = new Message();
        m.setMessageId(messageId);
        m.setGroupId(groupId);
        m.setUserQq("u1");
        m.setMessageType(Message.MessageType.TEXT);
        m.setContent("hello");
        return m;
    }

    @Test
    @DisplayName("同群相同 messageId：幂等跳过，不再落库/广播")
    void sameGroupDuplicateSkipped() {
        when(messageRepository.existsByMessageIdAndGroupId("mid-1", "g1")).thenReturn(true);

        Message result = messageService.saveMessage(buildMsg("mid-1", "g1"));

        assertEquals("mid-1", result.getMessageId());
        verify(messageRepository, never()).save(any());
        verify(messageBroadcastService, never()).broadcastNewMessage(any());
    }

    @Test
    @DisplayName("跨群相同 messageId：不算重复，正常落库（按 (群,消息ID) 判重）")
    void crossGroupSameMessageIdSaved() {
        // g1 已有 mid-1；现在 g2 也来一条 mid-1，(g2, mid-1) 不存在 → 必须入库
        when(messageRepository.existsByMessageIdAndGroupId("mid-1", "g2")).thenReturn(false);

        Message saved = messageService.saveMessage(buildMsg("mid-1", "g2"));

        verify(messageRepository, times(1)).save(any(Message.class));
        verify(messageBroadcastService, times(1)).broadcastNewMessage(saved);
    }

    @Test
    @DisplayName("messageId 为空：不判重，直接落库")
    void blankMessageIdSkipsDedup() {
        Message saved = messageService.saveMessage(buildMsg(null, "g1"));

        verify(messageRepository, never()).existsByMessageIdAndGroupId(any(), any());
        verify(messageRepository, times(1)).save(any(Message.class));
        assertNotNull(saved);
    }
}
