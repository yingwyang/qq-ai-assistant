package com.qqai.service;

import com.qqai.capability.im.ImGateway;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class PrivateMessageReplyServiceTest {

    private PrivateMessageReplyService service(AstrBotService astrBot, ImGateway gateway) {
        PrivateMessageReplyService s = new PrivateMessageReplyService();
        ReflectionTestUtils.setField(s, "astrBotService", astrBot);
        ReflectionTestUtils.setField(s, "imGateway", gateway);
        ReflectionTestUtils.setField(s, "maxReplyChars", 50);
        AiReplySettingsService settings = new AiReplySettingsService();
        ReflectionTestUtils.setField(settings, "enabled", true);
        ReflectionTestUtils.setField(settings, "privateEnabled", true);
        ReflectionTestUtils.setField(s, "aiReplySettingsService", settings);
        return s;
    }

    @Test
    void sendsPrivateReplyWhenModelReturnsText() throws Exception {
        AstrBotService astrBot = mock(AstrBotService.class);
        ImGateway gateway = mock(ImGateway.class);
        when(astrBot.chat(anyString(), org.mockito.ArgumentMatchers.isNull(), anyString()))
                .thenReturn("好的，收到。");
        when(gateway.sendPrivateMessage("10001", "好的，收到。")).thenReturn(true);

        service(astrBot, gateway).replyAsync("10001", "private_10001", "在吗");

        verify(gateway).sendPrivateMessage("10001", "好的，收到。");
    }

    @Test
    void blankMessageDoesNotCallModelOrSend() {
        AstrBotService astrBot = mock(AstrBotService.class);
        ImGateway gateway = mock(ImGateway.class);

        service(astrBot, gateway).replyAsync("10001", "private_10001", "   ");

        verify(gateway, never()).sendPrivateMessage(anyString(), anyString());
    }

    @Test
    void stripsToolCallJsonAndTruncates() {
        String cleaned = PrivateMessageReplyService.cleanReply(
                "{\"id\":\"call_1\",\"name\":\"send_message_to_user\"} 你好呀");
        assertFalse(cleaned.contains("send_message_to_user"));
        assertTrue(cleaned.contains("你好呀"));

        PrivateMessageReplyService s = service(mock(AstrBotService.class), mock(ImGateway.class));
        String longText = "字".repeat(80);
        assertEquals(50, s.truncateReply(longText).length());
        assertEquals("短句", s.truncateReply("短句"));
    }

    @Test
    void promptIncludesMemoryAndRecordsSuccessfulTurn() throws Exception {
        AstrBotService astrBot = mock(AstrBotService.class);
        ImGateway gateway = mock(ImGateway.class);
        AiReplyMemoryService memory = mock(AiReplyMemoryService.class);
        when(memory.render("PRIVATE", "private_10001"))
                .thenReturn("【最近的 AI 对话】\n对方: 上一问\n你: 上一答");
        when(astrBot.chat(anyString(), org.mockito.ArgumentMatchers.isNull(), anyString()))
                .thenReturn("新答");
        when(gateway.sendPrivateMessage("10001", "新答")).thenReturn(true);

        PrivateMessageReplyService s = service(astrBot, gateway);
        ReflectionTestUtils.setField(s, "aiReplyMemoryService", memory);
        s.replyAsync("10001", "private_10001", "新问");

        String prompt = ReflectionTestUtils.invokeMethod(s, "buildPrompt", "private_10001", "新问");
        assertTrue(prompt.contains("上一问"));
        verify(memory).record("PRIVATE", "private_10001", "10001", "新问", "新答");
    }

    @Test
    void failedSendDoesNotRecordMemory() throws Exception {
        AstrBotService astrBot = mock(AstrBotService.class);
        ImGateway gateway = mock(ImGateway.class);
        AiReplyMemoryService memory = mock(AiReplyMemoryService.class);
        when(astrBot.chat(anyString(), org.mockito.ArgumentMatchers.isNull(), anyString()))
                .thenReturn("新答");
        when(gateway.sendPrivateMessage("10001", "新答")).thenReturn(false);

        PrivateMessageReplyService s = service(astrBot, gateway);
        ReflectionTestUtils.setField(s, "aiReplyMemoryService", memory);
        s.replyAsync("10001", "private_10001", "新问");

        verify(memory, never()).record(anyString(), anyString(), anyString(), anyString(), anyString());
    }
}
