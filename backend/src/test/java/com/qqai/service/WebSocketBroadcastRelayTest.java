package com.qqai.service;

import com.qqai.websocket.FrontendMessageWebSocketHandler;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.redis.core.StringRedisTemplate;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

class WebSocketBroadcastRelayTest {

    private StringRedisTemplate redis;
    private FrontendMessageWebSocketHandler handler;

    @BeforeEach
    void setUp() {
        redis = mock(StringRedisTemplate.class);
        handler = mock(FrontendMessageWebSocketHandler.class);
    }

    @Test
    void publishesEnvelopeAndDeliversLocallyOnce() {
        WebSocketBroadcastRelay relay = new WebSocketBroadcastRelay(redis, true, handler);
        String payload = "{\"type\":\"new_message\",\"groupId\":\"g1\"}";

        assertTrue(relay.tryPublish("g1", payload));

        ArgumentCaptor<String> envelope = ArgumentCaptor.forClass(String.class);
        verify(redis).convertAndSend(eq(WebSocketBroadcastRelay.CHANNEL), envelope.capture());
        assertTrue(envelope.getValue().contains("\"groupId\":\"g1\""));
        assertTrue(envelope.getValue().contains(relay.instanceId()));
        assertTrue(envelope.getValue().contains("new_message"));
        verify(handler).broadcastToGroup("g1", payload);
        verifyNoMoreInteractions(handler);
    }

    @Test
    void publishFailureReturnsFalseWithoutLocalDelivery() {
        when(redis.convertAndSend(anyString(), anyString())).thenThrow(new RuntimeException("redis down"));
        WebSocketBroadcastRelay relay = new WebSocketBroadcastRelay(redis, true, handler);

        assertFalse(relay.tryPublish("g1", "{}"), "发布失败应返回 false，让调用方回退 RabbitMQ");
        verifyNoInteractions(handler);
    }

    @Test
    void messageFromOtherInstanceIsDeliveredLocally() {
        WebSocketBroadcastRelay relay = new WebSocketBroadcastRelay(redis, true, handler);
        relay.onRedisMessage("{\"origin\":\"other-instance\",\"groupId\":\"g1\",\"payload\":\"{\\\"type\\\":\\\"message_update\\\"}\"}");

        verify(handler).broadcastToGroup("g1", "{\"type\":\"message_update\"}");
    }

    @Test
    void messageFromSameInstanceIsNotDeliveredTwice() {
        WebSocketBroadcastRelay relay = new WebSocketBroadcastRelay(redis, true, handler);
        relay.tryPublish("g1", "{\"type\":\"new_message\"}");
        ArgumentCaptor<String> envelope = ArgumentCaptor.forClass(String.class);
        verify(redis).convertAndSend(eq(WebSocketBroadcastRelay.CHANNEL), envelope.capture());
        reset(handler);

        relay.onRedisMessage(envelope.getValue());

        verifyNoInteractions(handler);
    }

    @Test
    void disabledNeverPublishes() {
        WebSocketBroadcastRelay relay = new WebSocketBroadcastRelay(redis, false, handler);

        assertFalse(relay.tryPublish("g1", "{}"));
        verifyNoInteractions(redis);
        verifyNoInteractions(handler);
    }
}
