package com.qqai.adapter.chat;

import com.qqai.capability.chat.ChatPurpose;
import com.qqai.capability.chat.ChatReply;
import com.qqai.capability.chat.ChatRequest;
import com.qqai.exception.BizException;
import com.sun.net.httpserver.HttpServer;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/** 兜底通道：只在配置齐全时工作，且真的能对着一个 OpenAI 兼容端点拿到回答。 */
class OpenAiCompatChatProviderTest {

    private OpenAiCompatChatProvider provider;
    private HttpServer server;

    @BeforeEach
    void setUp() {
        provider = new OpenAiCompatChatProvider(new ObjectMapper());
    }

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    void disabledByDefaultAndMissingModelStillDisabled() throws Exception {
        assertFalse(provider.isAvailable(), "默认关闭");

        set("enabled", true);
        set("baseUrl", "http://127.0.0.1:9/v1");
        assertFalse(provider.isAvailable(), "没有 model 仍不可用");

        set("model", "m");
        assertTrue(provider.isAvailable());
    }

    @Test
    void endpointTrimsTrailingSlash() throws Exception {
        set("baseUrl", "http://127.0.0.1:9/v1///");
        assertEquals("http://127.0.0.1:9/v1/chat/completions", provider.endpoint());
    }

    @Test
    void parseReadsContentAndUsage() {
        String raw = "{\"choices\":[{\"message\":{\"content\":\"  ok  \"}}],"
                + "\"usage\":{\"prompt_tokens\":3,\"completion_tokens\":4,\"total_tokens\":7}}";

        ChatReply reply = provider.parse(raw);

        assertEquals("ok", reply.text());
        assertEquals(3, reply.promptTokens());
        assertEquals(4, reply.completionTokens());
        assertEquals(7, reply.totalTokens());
    }

    @Test
    void parseRejectsEmptyChoices() {
        assertThrows(BizException.class, () -> provider.parse("{\"choices\":[]}"));
        assertThrows(BizException.class, () -> provider.parse("not json"));
        assertThrows(BizException.class, () -> provider.parse(""));
    }

    @Test
    void callsOpenAiCompatibleEndpointWithBearerKey() throws Exception {
        AtomicReference<String> auth = new AtomicReference<>();
        AtomicReference<String> body = new AtomicReference<>();
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            auth.set(exchange.getRequestHeaders().getFirst("Authorization"));
            body.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] out = "{\"choices\":[{\"message\":{\"content\":\"兜底回答\"}}],\"usage\":{\"total_tokens\":9}}"
                    .getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, out.length);
            exchange.getResponseBody().write(out);
            exchange.close();
        });
        server.start();

        set("enabled", true);
        set("baseUrl", "http://127.0.0.1:" + server.getAddress().getPort() + "/v1");
        set("apiKey", "sk-test");
        set("model", "test-model");

        ChatReply reply = provider.chat(new ChatRequest(2L, "conv-1", "你好", List.of(),
                "test-model", null, null, "2488130337", null, ChatPurpose.CHAT));

        assertEquals("兜底回答", reply.text());
        assertEquals(9, reply.totalTokens());
        assertEquals("Bearer sk-test", auth.get());
        assertTrue(body.get().contains("\"model\":\"test-model\""), body.get());
        assertTrue(body.get().contains("\"你好\""), body.get());
        assertTrue(body.get().contains("\"stream\":false"), body.get());
    }

    @Test
    void refusesImages() throws Exception {
        set("enabled", true);
        set("baseUrl", "http://127.0.0.1:9/v1");
        set("model", "m");

        BizException e = assertThrows(BizException.class, () -> provider.chat(
                new ChatRequest(2L, "c", "看图", List.of("/images/image/1/a.jpg"), null, null, null,
                        null, null, ChatPurpose.CHAT)));

        assertEquals("AI_FALLBACK_TEXT_ONLY", e.getErrorCode());
    }

    @Test
    void enforcesConfiguredReadTimeoutAndSanitizesQuotaErrors() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            try (exchange) {
                exchange.getRequestBody().readAllBytes();
                if (exchange.getRequestHeaders().containsKey("Authorization")) {
                    byte[] message = "provider-private-detail".getBytes(StandardCharsets.UTF_8);
                    exchange.sendResponseHeaders(429, message.length);
                    exchange.getResponseBody().write(message);
                } else {
                    try { Thread.sleep(800); }
                    catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                    exchange.sendResponseHeaders(200, -1);
                }
            }
        });
        server.start();
        provider = new OpenAiCompatChatProvider(new ObjectMapper(), 250);
        set("enabled", true);
        set("baseUrl", "http://127.0.0.1:" + server.getAddress().getPort() + "/v1");
        set("model", "test");
        var request = new ChatRequest(1L, "test", "test", List.of(), null, null, null, null, null, ChatPurpose.CHAT);
        set("apiKey", "fixture");
        var quota = assertThrows(BizException.class, () -> provider.chat(request));
        assertEquals(429, quota.getCode());
        assertFalse(quota.getMessage().contains("provider-private-detail"));
        set("apiKey", "");
        var timeout = assertThrows(BizException.class, () -> provider.chat(request));
        assertEquals(504, timeout.getCode());
        assertEquals("AI_FALLBACK_TIMEOUT", timeout.getErrorCode());
    }

    private void set(String name, Object value) throws Exception {
        Field f = OpenAiCompatChatProvider.class.getDeclaredField(name);
        f.setAccessible(true);
        f.set(provider, value);
    }
}
