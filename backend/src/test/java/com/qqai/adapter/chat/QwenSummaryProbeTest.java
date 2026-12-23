package com.qqai.adapter.chat;
import com.qqai.capability.chat.*;
import com.qqai.entity.Message;
import com.qqai.service.AiSummaryParser;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.util.ReflectionTestUtils.setField;
class QwenSummaryProbeTest {
    @org.junit.jupiter.api.Test
    @org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable(named="QQAI_PROBE_KEY",matches=".+")
    void syntheticSummary() {
        var real = new OpenAiCompatChatProvider(new com.fasterxml.jackson.databind.ObjectMapper());
        setField(real,"enabled",true);
        setField(real,"baseUrl","https://token-plan.maas.qianwenaiapi.com/compatible-mode/v1");
        setField(real,"model","qwen3.6-flash");
        setField(real,"apiKey",System.getenv("QQAI_PROBE_KEY"));
        var primary = mock(ChatProvider.class);
        when(primary.chat(any())).thenReturn(new ChatReply("LLM 响应错误: All chat models failed: usage limit reached",null,null,null));
        var chain = new FallbackChatProvider(primary,real);
        var reply = chain.chat(new ChatRequest(1L,"probe","请摘要虚构消息：周五下午三点在图书馆开会。仅返回 JSON，summary 为包含图书馆的短句，tags 为字符串数组，sentiment 为 neutral。", java.util.List.of(),null,null,null,null,null,ChatPurpose.ANALYSIS));
        assertEquals(1,chain.fallbackUses());
        var message = new Message();
        message.setAiSummary(reply.text());
        var parser = new AiSummaryParser();
        parser.applyStructured(message,reply.text());
        var view = parser.toView(message);
        System.out.println("PROBE tokens="+reply.totalTokens()+" summary="+view.get("summary")+" tags="+view.get("tags"));
        assertTrue(message.getAiSummaryShort().contains("图书馆"));
        assertEquals("neutral",message.getAiSentiment());
        assertFalse(message.getAiTags().isBlank());
    }
}
