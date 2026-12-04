package com.qqai.websocket;

import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class FrontendMessageWebSocketBroadcastTest {

    @Test
    void broadcastOnlyTargetsGroupSubscribers() throws Exception {
        FrontendMessageWebSocketHandler handler = new FrontendMessageWebSocketHandler();

        WebSocketSession subscribed = mock(WebSocketSession.class);
        WebSocketSession other = mock(WebSocketSession.class);
        when(subscribed.getId()).thenReturn("s1");
        when(other.getId()).thenReturn("s2");
        when(subscribed.isOpen()).thenReturn(true);
        when(other.isOpen()).thenReturn(true);

        Map<String, WebSocketSession> sessions = new ConcurrentHashMap<>();
        sessions.put("s1", subscribed);
        sessions.put("s2", other);
        ReflectionTestUtils.setField(handler, "sessions", sessions);

        Map<String, Set<String>> groupSessions = new ConcurrentHashMap<>();
        groupSessions.put("g1", ConcurrentHashMap.newKeySet());
        groupSessions.get("g1").add("s1");
        ReflectionTestUtils.setField(handler, "groupSessions", groupSessions);

        handler.broadcastToGroup("g1", "{\"type\":\"ping\"}");

        verify(subscribed).sendMessage(any(TextMessage.class));
        verify(other, never()).sendMessage(any(TextMessage.class));
    }
}
