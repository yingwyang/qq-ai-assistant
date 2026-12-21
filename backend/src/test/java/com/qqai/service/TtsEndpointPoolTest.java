package com.qqai.service;

import com.qqai.config.GptSovitsConfig;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.test.util.ReflectionTestUtils;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * TTS 端点池：验证「同角色串行、异角色并行」与单端点退化为全局串行。
 *
 * <p>用两个本地 HTTP 桩模拟 GPT-SoVITS 实例（/set_gpt_weights、/set_sovits_weights、/tts），
 * 桩记录全局并发峰值，因此能证明「并行是真的并行」而不是看起来快。</p>
 */
class TtsEndpointPoolTest {

    private static final long SYNTH_DELAY_MS = 400;

    /** 跨桩共享的并发观测：进入 /tts 加一，峰值取 max */
    private static final AtomicInteger ACTIVE = new AtomicInteger();
    private static final AtomicInteger PEAK = new AtomicInteger();

    private final List<StubTts> stubs = new ArrayList<>();
    private CloseableHttpClient httpClient;
    private GptSovitsService service;

    @TempDir
    Path tempDir;

    @BeforeEach
    void setUp() {
        ACTIVE.set(0);
        PEAK.set(0);
        httpClient = HttpClients.createDefault();
    }

    @AfterEach
    void tearDown() throws Exception {
        for (StubTts s : stubs) {
            s.close();
        }
        httpClient.close();
    }

    private StubTts stub() throws IOException {
        StubTts s = new StubTts(SYNTH_DELAY_MS);
        stubs.add(s);
        return s;
    }

    private GptSovitsService buildService(String apiUrl, String apiUrls) {
        GptSovitsService svc = new GptSovitsService();
        ReflectionTestUtils.setField(svc, "gptSovitsApiUrl", apiUrl);
        ReflectionTestUtils.setField(svc, "gptSovitsApiUrls", apiUrls);
        ReflectionTestUtils.setField(svc, "refAudioPath", "ref_default.wav");
        ReflectionTestUtils.setField(svc, "promptText", "默认");
        ReflectionTestUtils.setField(svc, "promptLang", "zh");
        ReflectionTestUtils.setField(svc, "textLang", "zh");
        ReflectionTestUtils.setField(svc, "outputDir", tempDir.resolve("tts").toString());
        ReflectionTestUtils.setField(svc, "installDir", "");
        ReflectionTestUtils.setField(svc, "inferConfig", "");
        ReflectionTestUtils.setField(svc, "parallelInfer", true);
        ReflectionTestUtils.setField(svc, "autoDetectTextLang", false);
        ReflectionTestUtils.setField(svc, "splitBucket", false);
        ReflectionTestUtils.setField(svc, "speedFactor", 1.0d);
        ReflectionTestUtils.setField(svc, "cacheEnabled", false);
        // 这些用例验证独占 GSV 时的角色缓存/并行契约；共享实例的安全默认见下方 reload 用例。
        ReflectionTestUtils.setField(svc, "forceWeightReload", false);
        ReflectionTestUtils.setField(svc, "crossClientLockEnabled", false);
        ReflectionTestUtils.setField(svc, "chunkMaxChars", 400);
        ReflectionTestUtils.setField(svc, "fragmentIntervalMs", 0);
        ReflectionTestUtils.setField(svc, "queueTimeoutMs", 60000L);
        ReflectionTestUtils.setField(svc, "gptSovitsConfig", config());
        ReflectionTestUtils.setField(svc, "httpClient", httpClient);
        svc.init();
        return svc;
    }

    private static GptSovitsConfig config() {
        GptSovitsConfig cfg = new GptSovitsConfig();
        cfg.setModelRoot("D:/fake-model-root");
        cfg.setDefaultCharacter("A");
        List<GptSovitsConfig.CharacterConfig> chars = new ArrayList<>();
        chars.add(character("A", "a.ckpt", "a.pth", "ref_a.wav"));
        chars.add(character("B", "b.ckpt", "b.pth", "ref_b.wav"));
        cfg.setCharacters(chars);
        return cfg;
    }

    private static GptSovitsConfig.CharacterConfig character(String name, String gpt, String sovits, String ref) {
        GptSovitsConfig.CharacterConfig c = new GptSovitsConfig.CharacterConfig();
        c.setName(name);
        c.setLabel(name);
        c.setGptPath(gpt);
        c.setSovitsPath(sovits);
        c.setRefAudio(ref);
        c.setPromptText("参考" + name);
        c.setPromptLang("zh");
        c.setTextLang("zh");
        return c;
    }

    /** 两个端点 + 两个不同角色并发：应当真的重叠执行（峰值并发 2） */
    @Test
    void differentCharactersOnDifferentEndpointsRunInParallel() throws Exception {
        StubTts s1 = stub();
        StubTts s2 = stub();
        service = buildService(s1.baseUrl(), s1.baseUrl() + "," + s2.baseUrl());

        long elapsed = runConcurrently(
                new Call("A", "你好，我是甲"),
                new Call("B", "你好，我是乙"));

        assertEquals(2, PEAK.get(), "两个端点应同时推理");
        assertTrue(elapsed < SYNTH_DELAY_MS * 2 - 100,
                "并行耗时 " + elapsed + "ms 应明显小于串行下界 " + (SYNTH_DELAY_MS * 2) + "ms");
        assertEquals(1, s1.ttsCalls.get());
        assertEquals(1, s2.ttsCalls.get());
        // 每个端点各切一次权重（自己从空载切到目标角色），之后不再切换
        assertEquals(1, switchesOf(0));
        assertEquals(1, switchesOf(1));
    }

    /** 两个端点但同一角色：角色固定落到同一端点，必须串行（避免同实例权重串台） */
    @Test
    void sameCharacterStaysSerializedEvenWithTwoEndpoints() throws Exception {
        StubTts s1 = stub();
        StubTts s2 = stub();
        service = buildService(s1.baseUrl(), s1.baseUrl() + "," + s2.baseUrl());

        runConcurrently(
                new Call("A", "第一句"),
                new Call("A", "第二句"));

        assertEquals(1, PEAK.get(), "同角色并发不得超过 1");
        assertEquals(0, s2.ttsCalls.get(), "B 端点不应被 A 角色占用");
        assertEquals(1, switchesOf(0), "同角色连续请求只切一次权重");
    }

    /** 单端点：行为必须与旧实现一致——不同角色也全局串行 */
    @Test
    void singleEndpointKeepsGlobalSerialization() throws Exception {
        StubTts s1 = stub();
        service = buildService(s1.baseUrl(), "");

        runConcurrently(
                new Call("A", "甲说"),
                new Call("B", "乙说"));

        assertEquals(1, PEAK.get(), "单端点只能串行");
        assertEquals(2, s1.ttsCalls.get());
        assertEquals(2, switchesOf(0), "两个角色各切一次");
    }

    /** 同一角色连续三次：只切一次权重（避免每次请求都重新加载模型） */
    @Test
    void repeatedSameCharacterSwitchesWeightsOnce() throws Exception {
        StubTts s1 = stub();
        service = buildService(s1.baseUrl(), "");

        service.generateVoice("第一句", null, "A");
        service.generateVoice("第二句", null, "A");
        service.generateVoice("第三句", null, "A");

        assertEquals(1, switchesOf(0));
        assertEquals(3, s1.ttsCalls.get());
    }

    @Test
    void sharedEndpointReloadsWeightsEvenWhenLocalMemoryMatches() throws Exception {
        StubTts s1 = stub();
        service = buildService(s1.baseUrl(), "");
        ReflectionTestUtils.setField(service, "forceWeightReload", true);

        service.generateVoice("第一句", null, "A");
        service.generateVoice("第二句", null, "A");

        assertEquals(2, switchesOf(0), "另一客户端可能已切换 GSV，连续同角色也必须重载权重");
        assertEquals(4, s1.weightCalls.get(), "每次合成前 GPT + SoVITS 各重载一次");
        assertEquals(2, s1.ttsCalls.get());
    }

    /**
     * 端点记忆陈旧（实例在背后重启过、实际什么都没加载）：
     * 跳过切换 → 合成失败 → 清空记忆、强制重切一次权重后重试成功。
     */
    @Test
    void staleMemoryIsRepairedByForcedSwitchRetry() throws Exception {
        StubTts s1 = stub();
        service = buildService(s1.baseUrl(), "");

        service.generateVoice("第一句", null, "A");
        assertEquals(1, switchesOf(0));
        assertEquals(2, s1.weightCalls.get(), "首次加载：GPT + SoVITS 各一次");

        s1.failNextTts.set(1); // 模拟实例被重启：权重不在了，/tts 直接失败
        String url = service.generateVoice("第二句", null, "A");

        assertNotNull(url, "重试后必须拿到音频");
        assertEquals(3, s1.ttsCalls.get(), "首次成功 + 一次失败 + 一次重试");
        assertEquals(4, s1.weightCalls.get(), "重试必须真的重新切权重（再 2 次调用）");
        assertEquals(2, switchesOf(0), "切权重计数要反映这次补切");
    }

    /** 运维恢复：清空记忆后，下一次请求必须强制重新切换权重 */
    @Test
    void resetEndpointMemoryForcesNextSwitch() throws Exception {
        StubTts s1 = stub();
        StubTts s2 = stub();
        service = buildService(s1.baseUrl(), s1.baseUrl() + "," + s2.baseUrl());

        service.generateVoice("甲一", null, "A");
        service.generateVoice("乙一", null, "B");
        assertEquals(1, switchesOf(0));
        assertEquals(1, switchesOf(1));

        assertEquals(2, service.resetEndpointMemory(), "两个端点都记了已加载角色");
        assertNull(service.endpointStatus().get(0).get("loadedCharacter"));
        assertNull(service.endpointStatus().get(1).get("loadedCharacter"));

        service.generateVoice("甲二", null, "A");
        assertEquals(2, switchesOf(0), "清空后 A 必须重新切一次");
        assertEquals(1, switchesOf(1), "未被请求的端点不受影响");
    }

    /**
     * 3+ 请求挤同一端点：排队超过 queue-timeout-ms 的请求快速失败，而不是无限等待。
     * 一个端点上同角色串行，第一个请求占住锁 400ms，第二个只等 150ms → 必须抛错。
     */
    @Test
    void queuedRequestFailsFastWhenTimeoutExceeded() throws Exception {
        StubTts s1 = stub();
        service = buildService(s1.baseUrl(), "");
        ReflectionTestUtils.setField(service, "queueTimeoutMs", 150L);

        ExecutorService pool = Executors.newFixedThreadPool(1);
        try {
            Future<String> first = pool.submit(() -> service.generateVoice("占住端点", null, "A"));
            // 等第一个请求真正拿到锁（/tts 桩延迟 400ms，足够覆盖这里的等待）
            long deadline = System.currentTimeMillis() + 2000;
            while (s1.ttsCalls.get() == 0 && System.currentTimeMillis() < deadline) {
                Thread.sleep(10);
            }
            long begin = System.currentTimeMillis();
            IllegalStateException err = org.junit.jupiter.api.Assertions.assertThrows(
                    IllegalStateException.class,
                    () -> service.generateVoice("排在后面", null, "A"));
            long waited = System.currentTimeMillis() - begin;

            assertTrue(err.getMessage().contains("排队超过"), "错误要说明是排队超时: " + err.getMessage());
            assertTrue(waited >= 120 && waited < 350, "应在 150ms 左右快速失败，实际 " + waited + "ms");
            assertEquals(1, s1.ttsCalls.get(), "超时的请求不应打到实例上");
            assertNotNull(first.get(5, TimeUnit.SECONDS), "先到的请求照常完成");
        } finally {
            pool.shutdownNow();
        }
    }

    private int switchesOf(int index) {
        List<Map<String, Object>> status = service.endpointStatus();
        return ((Number) status.get(index).get("switches")).intValue();
    }

    private record Call(String character, String text) {
    }

    /** 并发发起 n 个合成请求，返回总耗时（ms）。任何异常都会让 Future.get 抛出。 */
    private long runConcurrently(Call... calls) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(calls.length);
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<String>> futures = new ArrayList<>();
            for (Call c : calls) {
                futures.add(pool.submit(() -> {
                    start.await();
                    return service.generateVoice(c.text(), null, c.character());
                }));
            }
            long begin = System.nanoTime();
            start.countDown();
            for (Future<String> f : futures) {
                f.get(10, TimeUnit.SECONDS);
            }
            return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - begin);
        } finally {
            pool.shutdownNow();
        }
    }

    /** 一个假的 GPT-SoVITS 实例：权重切换立即返回，/tts 延迟后返回几个字节 */
    private static final class StubTts implements AutoCloseable {
        final HttpServer server;
        final AtomicInteger ttsCalls = new AtomicInteger();
        final AtomicInteger weightCalls = new AtomicInteger();
        /** 让接下来 n 次 /tts 返回 500，用于模拟「实例重启后权重丢失」 */
        final AtomicInteger failNextTts = new AtomicInteger();
        final long delayMs;

        StubTts(long delayMs) throws IOException {
            this.delayMs = delayMs;
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/set_gpt_weights", ex -> {
                weightCalls.incrementAndGet();
                respond(ex, 200, "ok");
            });
            server.createContext("/set_sovits_weights", ex -> {
                weightCalls.incrementAndGet();
                respond(ex, 200, "ok");
            });
            server.createContext("/tts", ex -> {
                if (failNextTts.getAndUpdate(n -> n > 0 ? n - 1 : 0) > 0) {
                    ttsCalls.incrementAndGet();
                    respond(ex, 500, "weights lost");
                    return;
                }
                int now = ACTIVE.incrementAndGet();
                PEAK.accumulateAndGet(now, Math::max);
                ttsCalls.incrementAndGet();
                try {
                    Thread.sleep(delayMs);
                    respond(ex, 200, "RIFF0000WAVEfake");
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } finally {
                    ACTIVE.decrementAndGet();
                }
            });
            server.setExecutor(Executors.newCachedThreadPool());
            server.start();
        }

        String baseUrl() {
            return "http://127.0.0.1:" + server.getAddress().getPort();
        }

        private static void respond(HttpExchange ex, int code, String body) throws IOException {
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(code, bytes.length);
            try (OutputStream os = ex.getResponseBody()) {
                os.write(bytes);
            }
        }

        @Override
        public void close() {
            server.stop(0);
        }
    }
}
