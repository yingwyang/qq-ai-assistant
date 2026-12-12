package com.qqai.controller;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Timer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 后台健康摘要的数字要跟指标对得上：total/error 来自 Counter，avg/max 来自 Timer。
 */
class AdminMetricsControllerTest {

    private SimpleMeterRegistry registry;
    private AdminMetricsController controller;

    @BeforeEach
    void setUp() {
        registry = new SimpleMeterRegistry();
        controller = new AdminMetricsController(registry);
    }

    private void ai(String provider, String result, long ms) {
        Timer.builder("qqai.ai.chat").tag("result", result).tag("provider", provider)
                .register(registry).record(ms, java.util.concurrent.TimeUnit.MILLISECONDS);
        Counter.builder("qqai.ai.chat.total").tag("result", result).tag("provider", provider)
                .register(registry).increment();
    }

    @Test
    @SuppressWarnings("unchecked")
    void summarisesAiCountsAndLatency() {
        ai("astrbot", "ok", 100);
        ai("astrbot", "ok", 300);
        ai("fallback", "error", 800);

        Map<String, Object> body = (Map<String, Object>) controller.summary().getBody();
        assertEquals("ok", body.get("status"));
        Map<String, Object> ai = (Map<String, Object>) ((Map<String, Object>) body.get("data")).get("ai");
        assertEquals(3L, ((Number) ai.get("total")).longValue());
        assertEquals(1L, ((Number) ai.get("error")).longValue());
        assertEquals(66.7, ((Number) ai.get("successRate")).doubleValue(), 0.05);
        assertEquals(400.0, ((Number) ai.get("avgMs")).doubleValue(), 0.05);   // (100+300+800)/3
        assertEquals(800.0, ((Number) ai.get("maxMs")).doubleValue(), 0.05);
    }

    @Test
    @SuppressWarnings("unchecked")
    void emptyRegistryGivesNullSuccessRate() {
        Map<String, Object> body = (Map<String, Object>) controller.summary().getBody();
        Map<String, Object> inbound = (Map<String, Object>) ((Map<String, Object>) body.get("data")).get("inbound");
        assertEquals(0L, ((Number) inbound.get("total")).longValue());
        assertNull(inbound.get("successRate"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void nonOkResultsCountAsErrors() {
        // TTS 排队超时用 result=timeout，不能因为标签不叫 error 就当成成功
        Timer.builder("qqai.tts.queue").tag("result", "ok")
                .register(registry).record(10, java.util.concurrent.TimeUnit.MILLISECONDS);
        Counter.builder("qqai.tts.queue.total").tag("result", "ok").register(registry).increment();
        Timer.builder("qqai.tts.queue").tag("result", "timeout")
                .register(registry).record(60000, java.util.concurrent.TimeUnit.MILLISECONDS);
        Counter.builder("qqai.tts.queue.total").tag("result", "timeout").register(registry).increment();

        Map<String, Object> body = (Map<String, Object>) controller.summary().getBody();
        Map<String, Object> queue = (Map<String, Object>) ((Map<String, Object>) body.get("data")).get("ttsQueue");
        assertEquals(2L, ((Number) queue.get("total")).longValue());
        assertEquals(1L, ((Number) queue.get("error")).longValue());
        assertEquals(50.0, ((Number) queue.get("successRate")).doubleValue(), 0.05);
    }

    @Test
    @SuppressWarnings("unchecked")
    void aggregatesAcrossChannels() {
        Timer.builder("qqai.reply.send").tag("result", "ok").tag("channel", "group")
                .register(registry).record(50, java.util.concurrent.TimeUnit.MILLISECONDS);
        Counter.builder("qqai.reply.send.total").tag("result", "ok").tag("channel", "group")
                .register(registry).increment();
        Timer.builder("qqai.reply.send").tag("result", "error").tag("channel", "private")
                .register(registry).record(150, java.util.concurrent.TimeUnit.MILLISECONDS);
        Counter.builder("qqai.reply.send.total").tag("result", "error").tag("channel", "private")
                .register(registry).increment();

        Map<String, Object> body = (Map<String, Object>) controller.summary().getBody();
        Map<String, Object> reply = (Map<String, Object>) ((Map<String, Object>) body.get("data")).get("reply");
        assertEquals(2L, ((Number) reply.get("total")).longValue());
        assertEquals(1L, ((Number) reply.get("error")).longValue());
        assertEquals(100.0, ((Number) reply.get("avgMs")).doubleValue(), 0.05);
    }
}
