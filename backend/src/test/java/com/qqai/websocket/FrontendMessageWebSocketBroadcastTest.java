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
    void scopedDeliveryWorksForGlobalAndSingleGroupSubscriptions() throws Exception {
        var handler = new FrontendMessageWebSocketHandler();
        var bindings = mock(com.qqai.repository.UserQqBindingRepository.class);
        var groups = mock(com.qqai.repository.GroupRepository.class);
        var official = mock(com.qqai.service.OfficialBindingService.class);
        ReflectionTestUtils.setField(handler, "userQqBindingRepository", bindings);
        ReflectionTestUtils.setField(handler, "groupRepository", groups);
        ReflectionTestUtils.setField(handler, "officialBindingService", official);
        for (long uid = 1; uid <= 2; uid++) {
            var session = mock(WebSocketSession.class);
            String account = Long.toString(uid);
            when(session.getId()).thenReturn(account);
            when(session.isOpen()).thenReturn(true);
            when(session.getAttributes()).thenReturn(Map.of(com.qqai.config.JwtHandshakeInterceptor.ATTR_USER_ID, uid));
            var binding = new com.qqai.entity.UserQqBinding();
            binding.setQqNumber(account);
            when(bindings.findByUserIdAndActiveTrue(uid)).thenReturn(List.of(binding));
            var group = new com.qqai.entity.Group();
            group.setGroupId("shared");
            group.setOwnerQq(account);
            when(groups.findByOwnerQqInAndActiveTrue(List.of(account))).thenReturn(List.of(group));
            when(official.groupIds(uid)).thenReturn(List.of("bot"));
            handler.afterConnectionEstablished(session);
            String action = uid == 1 ? "subscribe_all" : "subscribe";
            handler.handleTextMessage(session, new TextMessage("{\"action\":\"" + action + "\",\"groupId\":\"shared\"}"));
            clearInvocations(session);
            for (String sender : List.of("1", "2")) {
                handler.broadcastToGroup("shared", "{\"type\":\"new_message\",\"message\":{\"selfQq\":\"" + sender + "\"}}");
                handler.broadcastToGroup("shared", "{\"type\":\"message_recalled\",\"selfQq\":\"" + sender + "\"}");
                verify(session, times(account.equals(sender) ? 2 : 0)).sendMessage(any(TextMessage.class));
                clearInvocations(session);
            }
            handler.broadcastToGroup("shared", "{\"type\":\"message_update\"}");
            handler.broadcastToGroup("bot", "{\"type\":\"message_update\",\"message\":{\"selfQq\":\"official\"}}");
            verify(session, times(uid == 1 ? 1 : 0)).sendMessage(any(TextMessage.class));
            handler.afterConnectionClosed(session, org.springframework.web.socket.CloseStatus.NORMAL);
        }
    }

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
