package com.qqai.service;

import com.qqai.capability.im.ImGateway;
import com.qqai.capability.im.ImSendResult;
import com.qqai.kb.KbProperties;
import com.qqai.kb.KbSearchService;
import com.qqai.kb.KbSnippet;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class GroupMessageReplyServiceTest {

    private GroupMessageReplyService service(AstrBotService astrBot, ImGateway gateway,
                                             AiReplySettingsService settings) {
        GroupMessageReplyService s = new GroupMessageReplyService();
        ReflectionTestUtils.setField(s, "astrBotService", astrBot);
        ReflectionTestUtils.setField(s, "imGateway", gateway);
        ReflectionTestUtils.setField(s, "aiReplySettingsService", settings);
        ReflectionTestUtils.setField(s, "maxReplyChars", 50);
        return s;
    }

    @Test
    void sendsGroupReplyWhenAllowed() throws Exception {
        AstrBotService astrBot = mock(AstrBotService.class);
        ImGateway gateway = mock(ImGateway.class);
        AiReplySettingsService settings = mock(AiReplySettingsService.class);
        when(settings.isAllowed("1082243522", "10001", false)).thenReturn(true);
        when(astrBot.chat(anyString(), isNull(), anyString())).thenReturn("这是群回复");
        when(gateway.sendGroupMessage("1082243522", "这是群回复"))
                .thenReturn(new ImSendResult(true, "m1", null));

        service(astrBot, gateway, settings).replyAsync("1082243522", "2488130337", "10001", "张三", "@机器人 在吗");

        verify(gateway).sendGroupMessage("1082243522", "这是群回复");
        String prompt = (String) ReflectionTestUtils.invokeMethod(
                service(astrBot, gateway, settings), "buildPrompt",
                "1082243522", "2488130337", "10001", "张三", "在吗");
        assertTrue(prompt.contains("在吗"));
        assertTrue(prompt.contains("张三"));
    }

    @Test
    void deniedGroupDoesNotCallModel() throws Exception {
        AstrBotService astrBot = mock(AstrBotService.class);
        ImGateway gateway = mock(ImGateway.class);
        AiReplySettingsService settings = mock(AiReplySettingsService.class);
        when(settings.isAllowed(anyString(), anyString(), org.mockito.ArgumentMatchers.eq(false))).thenReturn(false);

        service(astrBot, gateway, settings).replyAsync("1082243522", "2488130337", "10001", "张三", "在吗");

        verify(gateway, never()).sendGroupMessage(anyString(), anyString());
        verify(astrBot, never()).chat(anyString(), isNull(), anyString());
    }

    @Test
    void promptIncludesMemoryAndRecordsSuccessfulTurn() throws Exception {
        AstrBotService astrBot = mock(AstrBotService.class);
        ImGateway gateway = mock(ImGateway.class);
        AiReplySettingsService settings = mock(AiReplySettingsService.class);
        AiReplyMemoryService memory = mock(AiReplyMemoryService.class);
        when(settings.isAllowed("1082243522", "10001", false)).thenReturn(true);
        when(memory.render("GROUP", "1082243522#2488130337"))
                .thenReturn("【最近的 AI 对话】\n对方: 上一问\n你: 上一答");
        when(astrBot.chat(anyString(), isNull(), anyString())).thenReturn("这是群回复");
        when(gateway.sendGroupMessage("1082243522", "这是群回复"))
                .thenReturn(new ImSendResult(true, "m1", null));

        GroupMessageReplyService s = service(astrBot, gateway, settings);
        ReflectionTestUtils.setField(s, "aiReplyMemoryService", memory);
        s.replyAsync("1082243522", "2488130337", "10001", "张三", "在吗");

        String prompt = (String) ReflectionTestUtils.invokeMethod(
                s, "buildPrompt", "1082243522", "2488130337", "10001", "张三", "在吗");
        assertTrue(prompt.contains("上一问"));
        verify(memory).record("GROUP", "1082243522#2488130337", "10001", "在吗", "这是群回复");
    }

    @Test
    void groupReplyRetrievesHistoryForTheReceivingAccountNotWholeGroup() throws Exception {
        KbSearchService kb = mock(KbSearchService.class);
        when(kb.searchWithNeighbors("1082243522", "2488130337", "部署到哪台机器", 5))
                .thenReturn(List.of(new KbSnippet(11L, LocalDateTime.now(), "甲", "仅账号2488130337可见", 1.0)));
        GroupMessageReplyService s = service(mock(AstrBotService.class), mock(ImGateway.class),
                mock(AiReplySettingsService.class));
        ReflectionTestUtils.setField(s, "kbSearchService", kb);
        ReflectionTestUtils.setField(s, "kbProperties", new KbProperties());

        String prompt = s.buildPrompt("1082243522", "2488130337", "10001", "张三", "部署到哪台机器");

        assertTrue(prompt.contains("仅账号2488130337可见"));
        verify(kb).searchWithNeighbors("1082243522", "2488130337", "部署到哪台机器", 5);
    }
}
