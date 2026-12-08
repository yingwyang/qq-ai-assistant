package com.qqai.adapter.chat;

import com.qqai.capability.HealthStatus;
import com.qqai.capability.chat.ChatProvider;
import com.qqai.capability.chat.ChatPurpose;
import com.qqai.capability.chat.ChatReply;
import com.qqai.capability.chat.ChatRequest;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.ResourceAccessException;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** 兜底装饰器只该在「AstrBot 不可达」时接管，4xx 必须原样抛出。 */
class FallbackChatProviderTest {

    private final ChatProvider primary = mock(ChatProvider.class);
    private final OpenAiCompatChatProvider fallback = mock(OpenAiCompatChatProvider.class);
    private final FallbackChatProvider provider = new FallbackChatProvider(primary, fallback);
    private final ChatRequest request = new ChatRequest(2L, "conv-1", "你好", List.of(),
            null, null, null, "2488130337", null, ChatPurpose.CHAT);

    @org.junit.jupiter.api.BeforeEach
    void initMarkers() throws Exception {
        // 直接 new 出来的对象没有 Spring 注入，手动补齐默认标记（与 application.yml 默认值一致）
        setField(provider, "errorMarkers",
                "LLM 响应错误,All chat models failed,AuthenticationError,Insufficient Balance,Token is invalid");
    }

    @Test
    void passesThroughWhenAstrBotHealthy() {
        when(primary.chat(request)).thenReturn(new ChatReply("astrbot", 1, 2, 3));

        ChatReply reply = provider.chat(request);

        assertEquals("astrbot", reply.text());
        assertEquals(0, provider.fallbackUses());
        verifyNoInteractions(fallback);
    }

    @Test
    void fallsBackOnConnectionFailure() {
        when(primary.chat(request)).thenThrow(new ResourceAccessException("Connection refused"));
        when(fallback.isAvailable()).thenReturn(true);
        when(fallback.chat(request)).thenReturn(new ChatReply("兜底", null, null, null));

        ChatReply reply = provider.chat(request);

        assertEquals("兜底", reply.text());
        assertEquals(1, provider.fallbackUses());
        verify(fallback).chat(request);
    }

    @Test
    void doesNotFallbackOn4xx() {
        when(primary.chat(request))
                .thenThrow(HttpClientErrorException.create(HttpStatus.BAD_REQUEST, "bad", null, null, null));

        assertThrows(HttpClientErrorException.class, () -> provider.chat(request));
        assertEquals(0, provider.fallbackUses());
        verify(fallback, never()).chat(any());
    }

    @Test
    void rethrowsOriginalWhenFallbackNotConfigured() {
        ResourceAccessException cause = new ResourceAccessException("Connection refused");
        when(primary.chat(request)).thenThrow(cause);
        when(fallback.isAvailable()).thenReturn(false);

        ResourceAccessException thrown = assertThrows(ResourceAccessException.class, () -> provider.chat(request));

        assertSame(cause, thrown);
        assertEquals(0, provider.fallbackUses());
        verify(fallback, never()).chat(any());
    }

    @Test
    void healthReportsFallbackWhenAstrBotDown() {
        when(primary.health()).thenReturn(new HealthStatus(false, "Connection refused"));
        when(fallback.isAvailable()).thenReturn(true);
        when(fallback.describe()).thenReturn("m @ http://x");

        HealthStatus status = provider.health();

        assertTrue(status.healthy());
        assertTrue(status.detail().contains("兜底"));
    }

    @Test
    void healthStaysDownWhenFallbackMissing() {
        when(primary.health()).thenReturn(new HealthStatus(false, "Connection refused"));
        when(fallback.isAvailable()).thenReturn(false);

        assertFalse(provider.health().healthy());
    }

    /** AstrBot 在供应商 402/401 时回 200 + 错误文本：同样必须触发兜底。 */
    @Test
    void fallsBackWhenAstrBotReturnsUpstreamErrorText() {
        when(primary.chat(request)).thenReturn(new ChatReply(
                "LLM 响应错误: All chat models failed: Error code: 402 - Insufficient Balance", null, null, null));
        when(fallback.isAvailable()).thenReturn(true);
        when(fallback.chat(request)).thenReturn(new ChatReply("兜底", null, null, null));

        ChatReply reply = provider.chat(request);

        assertEquals("兜底", reply.text());
        assertEquals(1, provider.fallbackUses());
    }

    @Test
    void normalAnswerIsNotMistakenForUpstreamError() {
        when(primary.chat(request)).thenReturn(new ChatReply("正常回答，余额足够，没有错误", null, null, null));

        assertEquals("正常回答，余额足够，没有错误", provider.chat(request).text());
        assertEquals(0, provider.fallbackUses());
        verify(fallback, never()).chat(any());
    }

    @Test
    void upstreamErrorWithoutFallbackKeepsOriginalText() {
        when(primary.chat(request)).thenReturn(new ChatReply("LLM 响应错误: All chat models failed", null, null, null));
        when(fallback.isAvailable()).thenReturn(false);

        assertEquals("LLM 响应错误: All chat models failed", provider.chat(request).text());
        assertEquals(0, provider.fallbackUses());
    }

    /** 组合链路：AstrBot 抛连不上 → 真实兜底客户端打到本地 OpenAI 兼容端点 → 拿到回答。 */
    @Test
    void fallbackChainWorksAgainstRealEndpoint() throws Exception {
        com.sun.net.httpserver.HttpServer server =
                com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            byte[] out = "{\"choices\":[{\"message\":{\"content\":\"组合链路回答\"}}]}"
                    .getBytes(java.nio.charset.StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, out.length);
            exchange.getResponseBody().write(out);
            exchange.close();
        });
        server.start();
        try {
            OpenAiCompatChatProvider real = new OpenAiCompatChatProvider(new com.fasterxml.jackson.databind.ObjectMapper());
            setField(real, "enabled", true);
            setField(real, "baseUrl", "http://127.0.0.1:" + server.getAddress().getPort() + "/v1");
            setField(real, "model", "m");

            ChatProvider down = mock(ChatProvider.class);
            when(down.chat(request)).thenThrow(new ResourceAccessException("Connection refused"));
            FallbackChatProvider chain = new FallbackChatProvider(down, real);

            ChatReply reply = chain.chat(request);

            assertEquals("组合链路回答", reply.text());
            assertEquals(1, chain.fallbackUses());
            assertTrue(chain.fallbackAvailable());
        }
        finally {
            server.stop(0);
        }
    }

    private static void setField(Object target, String name, Object value) throws Exception {
        java.lang.reflect.Field f = target.getClass().getDeclaredField(name);
        f.setAccessible(true);
        f.set(target, value);
    }
}
