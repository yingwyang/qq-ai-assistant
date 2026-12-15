package com.qqai.service;

import com.qqai.dto.webhook.BroadcastPayload;
import com.qqai.entity.Message;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class MessageBroadcastServiceTest {

    @Mock
    private MessageQueueService messageQueueService;

    @Mock
    private WebSocketBroadcastRelay relay;

    @InjectMocks
    private MessageBroadcastService service;

    private Message message;

    @BeforeEach
    void setUp() {
        message = new Message();
        message.setGroupId("g1");
        message.setContent("hello");
    }

    @Test
    void redisSuccessSkipsRabbit() {
        when(relay.tryPublish(eq("g1"), anyString())).thenReturn(true);

        service.broadcastNewMessage(message);

        ArgumentCaptor<String> json = ArgumentCaptor.forClass(String.class);
        verify(relay).tryPublish(eq("g1"), json.capture());
        assertTrue(json.getValue().contains("\"type\":\"new_message\""));
        assertTrue(json.getValue().contains("\"groupId\":\"g1\""));
        verifyNoInteractions(messageQueueService);
    }

    @Test
    void redisReturnsFalseFallsBackToRabbit() {
        when(relay.tryPublish(eq("g1"), anyString())).thenReturn(false);

        service.broadcastNewMessage(message);

        ArgumentCaptor<BroadcastPayload> payload = ArgumentCaptor.forClass(BroadcastPayload.class);
        verify(messageQueueService).sendBroadcast(payload.capture());
        assertEquals("g1", payload.getValue().getGroupId());
        assertTrue(payload.getValue().getJsonPayload().contains("\"type\":\"new_message\""));
    }

    @Test
    void relayExceptionFallsBackToRabbit() {
        when(relay.tryPublish(eq("g1"), anyString())).thenThrow(new RuntimeException("boom"));

        service.broadcastMessageUpdate(message);

        ArgumentCaptor<BroadcastPayload> payload = ArgumentCaptor.forClass(BroadcastPayload.class);
        verify(messageQueueService).sendBroadcast(payload.capture());
        assertEquals("g1", payload.getValue().getGroupId());
        assertTrue(payload.getValue().getJsonPayload().contains("\"type\":\"message_update\""));
    }

    @Test
    void missingRelayBeanFallsBackToRabbit() {
        MessageBroadcastService noRelay = new MessageBroadcastService();
        ReflectionTestUtils.setField(noRelay, "messageQueueService", messageQueueService);

        noRelay.broadcastNewMessage(message);

        verify(messageQueueService).sendBroadcast(any(BroadcastPayload.class));
    }
}
