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
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * qq 后端与仓库外客户端（DSH 朗读插件）共用一个 GSV 实例时的协调协议测试。
 *
 * <p>两个 GptSovitsService 实例模拟两个独立进程：各自有端点锁和本地记忆，
 * 只通过协调目录里的目录锁与共享状态文件协作。</p>
 */
class TtsCrossClientCoordinationTest {

    private final List<StubGsv> stubs = new ArrayList<>();
    private CloseableHttpClient httpClient;

    @TempDir
    Path tempDir;

    @BeforeEach
    void setUp() {
        httpClient = HttpClients.createDefault();
    }

    @AfterEach
    void tearDown() throws Exception {
        for (StubGsv stub : stubs) {
            stub.close();
        }
        httpClient.close();
    }

    @Test
    void endpointKeyMatchesNodeProtocol() {
        assertEquals("http_127_0_0_1_8000",
                GsvCrossProcessCoordinator.endpointKey("http://127.0.0.1:8000/"));
        assertEquals("http_localhost_8000",
                GsvCrossProcessCoordinator.endpointKey("HTTP://LOCALHOST:8000///"));
    }

    @Test
    void peerInvalidatesLocalMemoryThroughSharedState() throws Exception {
        StubGsv gsv = stub(0, 0);
        Path coordination = tempDir.resolve("coord-sequential");
        GptSovitsService serviceA = buildService(gsv.baseUrl(), coordination, false);
        GptSovitsService serviceB = buildService(gsv.baseUrl(), coordination, false);

        serviceA.generateVoice("甲一", null, "A");
        serviceB.generateVoice("乙一", null, "B");
        // serviceA 的本地记忆仍是 A，但共享状态已变成 B；必须重切 A，不能直接合成。
        serviceA.generateVoice("甲二", null, "A");

        assertEquals(3, gsv.gptWeightCalls.get(), "A → B → A 应真实切三次 GPT 权重");
        assertEquals(3, gsv.sovitsWeightCalls.get(), "A → B → A 应真实切三次 SoVITS 权重");
        assertEquals(0, gsv.mismatches.get(), "任何 /tts 都不能在错误权重上运行");
    }

    @Test
    void concurrentPeersAreSerializedAcrossSwitchAndSynthesis() throws Exception {
        StubGsv gsv = stub(80, 80);
        Path coordination = tempDir.resolve("coord-concurrent");
        GptSovitsService serviceA = buildService(gsv.baseUrl(), coordination, false);
        GptSovitsService serviceB = buildService(gsv.baseUrl(), coordination, false);

        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            Future<String> first = pool.submit(() -> {
                start.await();
                return serviceA.generateVoice("甲并发", null, "A");
            });
            Future<String> second = pool.submit(() -> {
                start.await();
                return serviceB.generateVoice("乙并发", null, "B");
            });
            start.countDown();
            assertNotNull(first.get(15, TimeUnit.SECONDS));
            assertNotNull(second.get(15, TimeUnit.SECONDS));
        } finally {
            pool.shutdownNow();
        }

        assertEquals(1, gsv.peakActive.get(),
                "共享锁应覆盖切权重到合成，两个服务实例的 GSV 请求不能交错");
        assertEquals(0, gsv.mismatches.get(), "并发跨客户端请求不能串音色");
        assertEquals(4, gsv.weightCalls.get(), "两个角色首次加载各切 GPT + SoVITS 一次");
    }

    @Test
    void resetEndpointMemoryAlsoClearsSharedState() throws Exception {
        StubGsv gsv = stub(0, 0);
        Path coordination = tempDir.resolve("coord-reset");
        GptSovitsService serviceA = buildService(gsv.baseUrl(), coordination, false);
        GptSovitsService serviceB = buildService(gsv.baseUrl(), coordination, false);

        serviceA.generateVoice("甲一", null, "A");
        serviceB.generateVoice("甲二", null, "A"); // 命中共享状态，跳过切换
        assertEquals(2, gsv.weightCalls.get());

        assertEquals(1, serviceA.resetEndpointMemory(), "本地或共享状态存在时都应报告清空一个端点");
        serviceB.generateVoice("甲三", null, "A");

        assertEquals(4, gsv.weightCalls.get(), "共享状态清空后，即使 serviceB 本地还记得 A 也必须重载");
        assertEquals(0, gsv.mismatches.get());
    }

    @Test
    void lockWaitTimeoutFailsBeforeTouchingGsv() throws Exception {
        StubGsv gsv = stub(0, 0);
        Path coordination = tempDir.resolve("coord-timeout");
        GsvCrossProcessCoordinator holder = new GsvCrossProcessCoordinator(
                coordination, gsv.baseUrl(), "test-holder", 5000, 500);
        GsvCrossProcessCoordinator waiter = new GsvCrossProcessCoordinator(
                coordination, gsv.baseUrl(), "test-waiter", 5000, 500);

        try (GsvCrossProcessCoordinator.Lease ignored = holder.acquire(1000)) {
            IllegalStateException error = assertThrows(
                    IllegalStateException.class,
                    () -> waiter.acquire(150));
            assertTrue(error.getMessage().contains("等待超时"), error.getMessage());
        }

        assertEquals(0, gsv.weightCalls.get());
        assertEquals(0, gsv.ttsCalls.get());
    }

    @Test
    void staleLockIsTakenOverAfterHeartbeatLeaseExpires() throws Exception {
        Path coordination = tempDir.resolve("coord-stale");
        String endpoint = "http://127.0.0.1:8000";
        GsvCrossProcessCoordinator coordinator = new GsvCrossProcessCoordinator(
                coordination, endpoint, "test", 120, 20);
        Files.createDirectories(coordinator.lockDir());
        Path owner = coordinator.lockDir().resolve("owner.json");
        Files.writeString(owner, "{\"token\":\"dead-owner\"}", StandardCharsets.UTF_8);
        Files.setLastModifiedTime(owner, FileTime.from(Instant.now().minusSeconds(5)));

        try (GsvCrossProcessCoordinator.Lease ignored = coordinator.acquire(1000)) {
            Path newOwner = coordinator.lockDir().resolve("owner.json");
            assertTrue(Files.isRegularFile(newOwner));
            assertFalse(Files.readString(newOwner).contains("dead-owner"));
        }
        assertFalse(Files.exists(coordinator.lockDir()), "释放后锁目录应被删除");
    }

    private StubGsv stub(long weightDelayMs, long ttsDelayMs) throws IOException {
        StubGsv gsv = new StubGsv(weightDelayMs, ttsDelayMs);
        stubs.add(gsv);
        return gsv;
    }

    private GptSovitsService buildService(String apiUrl, Path coordinationDir, boolean forceReload) {
        GptSovitsService service = new GptSovitsService();
        ReflectionTestUtils.setField(service, "gptSovitsApiUrl", apiUrl);
        ReflectionTestUtils.setField(service, "gptSovitsApiUrls", "");
        ReflectionTestUtils.setField(service, "refAudioPath", "ref_default.wav");
        ReflectionTestUtils.setField(service, "promptText", "默认");
        ReflectionTestUtils.setField(service, "promptLang", "zh");
        ReflectionTestUtils.setField(service, "textLang", "zh");
        ReflectionTestUtils.setField(service, "outputDir", tempDir.resolve("tts-" + System.nanoTime()).toString());
        ReflectionTestUtils.setField(service, "installDir", "");
        ReflectionTestUtils.setField(service, "inferConfig", "");
        ReflectionTestUtils.setField(service, "parallelInfer", true);
        ReflectionTestUtils.setField(service, "autoDetectTextLang", false);
        ReflectionTestUtils.setField(service, "splitBucket", false);
        ReflectionTestUtils.setField(service, "speedFactor", 1.0d);
        ReflectionTestUtils.setField(service, "cacheEnabled", false);
        ReflectionTestUtils.setField(service, "forceWeightReload", forceReload);
        ReflectionTestUtils.setField(service, "crossClientLockEnabled", true);
        ReflectionTestUtils.setField(service, "crossClientLockDir", coordinationDir.toString());
        ReflectionTestUtils.setField(service, "crossClientLockTimeoutMs", 5000L);
        ReflectionTestUtils.setField(service, "crossClientLockStaleMs", 5000L);
        ReflectionTestUtils.setField(service, "crossClientLockHeartbeatMs", 200L);
        ReflectionTestUtils.setField(service, "chunkMaxChars", 400);
        ReflectionTestUtils.setField(service, "fragmentIntervalMs", 0);
        ReflectionTestUtils.setField(service, "queueTimeoutMs", 60000L);
        ReflectionTestUtils.setField(service, "gptSovitsConfig", config());
        ReflectionTestUtils.setField(service, "httpClient", httpClient);
        service.init();
        return service;
    }

    private static GptSovitsConfig config() {
        GptSovitsConfig config = new GptSovitsConfig();
        config.setModelRoot("D:/fake-model-root");
        config.setDefaultCharacter("A");
        List<GptSovitsConfig.CharacterConfig> characters = new ArrayList<>();
        characters.add(character("A", "a.ckpt", "a.pth", "ref_a.wav"));
        characters.add(character("B", "b.ckpt", "b.pth", "ref_b.wav"));
        config.setCharacters(characters);
        return config;
    }

    private static GptSovitsConfig.CharacterConfig character(String name, String gpt, String sovits, String ref) {
        GptSovitsConfig.CharacterConfig config = new GptSovitsConfig.CharacterConfig();
        config.setName(name);
        config.setLabel(name);
        config.setGptPath(gpt);
        config.setSovitsPath(sovits);
        config.setRefAudio(ref);
        config.setPromptText("参考" + name);
        config.setPromptLang("zh");
        config.setTextLang("zh");
        return config;
    }

    /**
     * 状态化 GSV 桩：记录全局已加载权重，并核对每次 /tts 使用的参考音频是否与当前权重一致。
     */
    private static final class StubGsv implements AutoCloseable {
        final HttpServer server;
        final long weightDelayMs;
        final long ttsDelayMs;
        final AtomicInteger weightCalls = new AtomicInteger();
        final AtomicInteger gptWeightCalls = new AtomicInteger();
        final AtomicInteger sovitsWeightCalls = new AtomicInteger();
        final AtomicInteger ttsCalls = new AtomicInteger();
        final AtomicInteger mismatches = new AtomicInteger();
        final AtomicInteger active = new AtomicInteger();
        final AtomicInteger peakActive = new AtomicInteger();
        volatile String loadedGpt = "";
        volatile String loadedSovits = "";

        StubGsv(long weightDelayMs, long ttsDelayMs) throws IOException {
            this.weightDelayMs = weightDelayMs;
            this.ttsDelayMs = ttsDelayMs;
            server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/set_gpt_weights", ex -> handleWeight(ex, true));
            server.createContext("/set_sovits_weights", ex -> handleWeight(ex, false));
            server.createContext("/tts", this::handleTts);
            server.setExecutor(Executors.newCachedThreadPool());
            server.start();
        }

        String baseUrl() {
            return "http://127.0.0.1:" + server.getAddress().getPort();
        }

        private void handleWeight(HttpExchange ex, boolean gpt) throws IOException {
            try {
                enterAndDelay(weightDelayMs);
                String rawQuery = ex.getRequestURI().getRawQuery();
                String decoded = URLDecoder.decode(rawQuery == null ? "" : rawQuery, StandardCharsets.UTF_8);
                String character = decoded.contains("a.ckpt") || decoded.contains("a.pth") ? "A"
                        : decoded.contains("b.ckpt") || decoded.contains("b.pth") ? "B" : "";
                weightCalls.incrementAndGet();
                if (gpt) {
                    gptWeightCalls.incrementAndGet();
                    loadedGpt = character;
                } else {
                    sovitsWeightCalls.incrementAndGet();
                    loadedSovits = character;
                }
                respond(ex, 200, "ok");
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                respond(ex, 500, "interrupted");
            } finally {
                active.decrementAndGet();
            }
        }

        private void handleTts(HttpExchange ex) throws IOException {
            try {
                enterAndDelay(ttsDelayMs);
                String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                String expected = body.contains("ref_a.wav") ? "A" : body.contains("ref_b.wav") ? "B" : "";
                if (!expected.equals(loadedGpt) || !expected.equals(loadedSovits)) {
                    mismatches.incrementAndGet();
                }
                ttsCalls.incrementAndGet();
                respond(ex, 200, "RIFF0000WAVEfake");
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                respond(ex, 500, "interrupted");
            } finally {
                active.decrementAndGet();
            }
        }

        private void enterAndDelay(long delayMs) throws InterruptedException {
            int now = active.incrementAndGet();
            peakActive.accumulateAndGet(now, Math::max);
            if (delayMs > 0) {
                Thread.sleep(delayMs);
            }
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
