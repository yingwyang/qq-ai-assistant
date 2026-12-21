package com.qqai.service;

import com.qqai.entity.Message;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class GroupTypeRecognitionScopeTest {

    @Test
    void samplesAndCacheAreIsolatedByReceiverAccount() throws Exception {
        MessageService messages = mock(MessageService.class);
        AstrBotService astrBot = mock(AstrBotService.class);
        PromptTemplateService prompts = mock(PromptTemplateService.class);
        Message sampleA = new Message();
        sampleA.setContent("marker-account-A");
        sampleA.setUserNickname("甲");
        Message sampleB = new Message();
        sampleB.setContent("marker-account-B");
        sampleB.setUserNickname("乙");
        when(messages.getRecentActiveMessages("1082243522", "2488130337", 50)).thenReturn(List.of(sampleA));
        when(messages.getRecentActiveMessages("1082243522", "3649735451", 50)).thenReturn(List.of(sampleB));
        when(prompts.render(eq("type.recognition"), isNull(), anyMap())).thenReturn("识别");
        when(astrBot.chat(eq("识别"), isNull(), eq("type.recognition"), isNull())).thenAnswer(inv ->
                "{\"groupType\":\"GAME\",\"confidence\":0.9,\"reason\":\"A\"}");

        GroupTypeRecognitionService service = new GroupTypeRecognitionService();
        ReflectionTestUtils.setField(service, "astrBotService", astrBot);
        ReflectionTestUtils.setField(service, "messageService", messages);
        ReflectionTestUtils.setField(service, "promptTemplateService", prompts);

        assertEquals("GAME", service.recognizeGroupType("1082243522", "2488130337", false).groupType);
        assertEquals("GAME", service.recognizeGroupType("1082243522", "2488130337", false).groupType,
                "同账号应命中自己的缓存");
        verify(messages, times(1)).getRecentActiveMessages("1082243522", "2488130337", 50);
        verify(messages, never()).getRecentActiveMessages("1082243522", "3649735451", 50);
        verify(astrBot, times(1)).chat(eq("识别"), isNull(), eq("type.recognition"), isNull());

        // 切换同群另一接收账号：既不能用 A 的样本，也不能命中 A 的 24h 缓存。
        when(astrBot.chat(eq("识别"), isNull(), eq("type.recognition"), isNull())).thenAnswer(inv ->
                "{\"groupType\":\"STUDY\",\"confidence\":0.8,\"reason\":\"B\"}");
        var resultB = service.recognizeGroupType("1082243522", "3649735451", false);
        assertEquals("STUDY", resultB.groupType);
        verify(messages, times(1)).getRecentActiveMessages("1082243522", "3649735451", 50);
        verify(astrBot, times(2)).chat(eq("识别"), isNull(), eq("type.recognition"), isNull());
    }

    @Test
    void missingReceiverCannotReadAnySampleOrCache() {
        MessageService messages = mock(MessageService.class);
        GroupTypeRecognitionService service = new GroupTypeRecognitionService();
        ReflectionTestUtils.setField(service, "messageService", messages);

        var result = service.recognizeGroupType("1082243522", " ", false);

        assertFalse(result.success);
        verify(messages, never()).getRecentActiveMessages(anyString(), anyString(), org.mockito.ArgumentMatchers.anyInt());
    }
}
