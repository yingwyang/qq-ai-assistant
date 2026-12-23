package com.qqai.controller;

import com.qqai.capability.chat.ChatProvider;
import com.qqai.common.SecurityHelper;
import com.qqai.kb.KbProperties;
import com.qqai.kb.KbSearchService;
import com.qqai.service.AstrBotConversationService;
import com.qqai.service.CreditService;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class AstrBotEvidenceTest {
    @ParameterizedTest
    @ValueSource(strings = {"empty", "unavailable", "disabled"})
    void noEvidenceStopsBeforeConversationBillingAndModel(String reason) {
        var controller = new AstrBotController();
        var security = mock(SecurityHelper.class);
        var properties = new KbProperties();
        var search = mock(KbSearchService.class);
        var conversations = mock(AstrBotConversationService.class);
        var credits = mock(CreditService.class);
        var provider = mock(ChatProvider.class);
        ReflectionTestUtils.setField(controller, "securityHelper", security);
        ReflectionTestUtils.setField(controller, "kbProperties", properties);
        ReflectionTestUtils.setField(controller, "kbSearchService", search);
        ReflectionTestUtils.setField(controller, "conversationService", conversations);
        ReflectionTestUtils.setField(controller, "creditService", credits);
        ReflectionTestUtils.setField(controller, "chatProvider", provider);
        when(security.getCurrentUserId()).thenReturn(2L);
        when(security.hasAccountAccess("g", "10001")).thenReturn(true);
        when(security.hasGroupAccess("g")).thenReturn(true);
        properties.setEnabled(!"disabled".equals(reason));
        if ("unavailable".equals(reason)) {
            when(search.searchWithNeighbors("g", "10001", "报名", 0)).thenThrow(new IllegalStateException("internal"));
        }
        var response = controller.sendMessage(Map.of("groupId", "g", "selfQq", "10001", "message", "报名", "useKb", true));
        assertEquals(200, response.getStatusCode().value());
        Map<?, ?> body = assertInstanceOf(Map.class, response.getBody());
        assertEquals(reason, body.get("kbStatus"));
        assertEquals(0, body.get("cost"));
        assertEquals(List.of(), body.get("citations"));
        assertFalse(body.toString().contains("internal"));
        verifyNoInteractions(conversations, credits, provider);
        if (!properties.isEnabled()) verifyNoInteractions(search);
    }
}
