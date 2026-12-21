package com.qqai.service;

import com.qqai.common.ProcessManager;
import com.qqai.config.GptSovitsConfig;
import com.qqai.config.GptSovitsConfig.CharacterConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.apache.hc.client5.http.classic.methods.HttpGet;
import org.apache.hc.client5.http.classic.methods.HttpPost;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.CloseableHttpResponse;
import org.apache.hc.core5.http.io.entity.StringEntity;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import jakarta.annotation.PostConstruct;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Service
public class GptSovitsService {

    private static final Logger log = LoggerFactory.getLogger(GptSovitsService.class);

    /**
     * TTS 端点池：每端点一把锁，锁内完成「切换权重 → 合成 → 落盘」。
     *
     * <p>GPT-SoVITS 的 /set_gpt_weights、/set_sovits_weights 是**服务端全局状态**，
     * 而「切换权重 → 调用 /tts 合成」是两步。若两个用户并发要不同音色：
     * A 切到 Eustia → B 切到 Kisaki → A 的合成请求用的是 Kisaki 的权重（声音串台）。
     * 单端点时只能把整段串行化（原实现），吞吐恒为 1。</p>
     *
     * <p>多端点（gpt-sovits.api-urls=8000,8001）时，同一进程内并行调用多个
     * GPT-SoVITS 实例：角色按配置顺序轮转固定到端点（角色→端点稳定，不来回搬运权重），
     * 不同角色的请求落在不同端点，可真正并行；同角色的请求仍在端点内串行，声音不会串台。
     * 端点数量为 1 时行为与旧实现完全一致（全局串行）。</p>
     */
    private final List<TtsEndpoint> endpoints = new java.util.concurrent.CopyOnWriteArrayList<>();

    /** 角色名 → 端点下标；init 时按角色配置顺序轮转分配，未配置的角色按哈希兜底 */
    private final Map<String, Integer> characterEndpointIndex = new java.util.concurrent.ConcurrentHashMap<>();

    /** 单个 GPT-SoVITS 实例：一把锁 + 自己当前加载的角色（权重是实例内的全局状态） */
    static final class TtsEndpoint {
        final String baseUrl;
        final java.util.concurrent.locks.ReentrantLock lock = new java.util.concurrent.locks.ReentrantLock();
        final GsvCrossProcessCoordinator coordinator;
        volatile String loadedCharacter;
        final java.util.concurrent.atomic.AtomicLong switches = new java.util.concurrent.atomic.AtomicLong();

        TtsEndpoint(String baseUrl, GsvCrossProcessCoordinator coordinator) {
            this.baseUrl = baseUrl;
            this.coordinator = coordinator;
        }
    }

    @Value("${gpt-sovits.api-url}")
    private String gptSovitsApiUrl;

    /**
     * 多端点池：逗号分隔的 base URL（如 http://127.0.0.1:8000,http://127.0.0.1:8001）。
     * 留空 = 只用 api-url 单端点，等价于旧的全局串行行为。
     */
    @Value("${gpt-sovits.api-urls:}")
    private String gptSovitsApiUrls;

    @Value("${gpt-sovits.token}")
    private String gptSovitsToken;

    @Value("${gpt-sovits.ref-audio-path}")
    private String refAudioPath;

    @Value("${gpt-sovits.prompt-text}")
    private String promptText;

    @Value("${gpt-sovits.prompt-lang}")
    private String promptLang;

    @Value("${gpt-sovits.text-lang}")
    private String textLang;

    @Value("${gpt-sovits.output-dir}")
    private String outputDir;

    /** GPT-SoVITS 安装目录（v2Pro / v5 均可；为空则回退到旧硬编码路径） */
    @Value("${gpt-sovits.install-dir:}")
    private String installDir;

    /** 启动时使用的推理配置（相对安装目录）；v5 必须显式指定，否则用默认 v2 配置 */
    @Value("${gpt-sovits.infer-config:}")
    private String inferConfig;

    /** 是否开启并行推理（默认开启：关闭时合成会提前结束） */
    @Value("${gpt-sovits.parallel-infer:true}")
    private boolean parallelInfer;

    /** 是否按输入文本自动识别合成语言（默认开启：纯汉字用 zh、含假名用 ja） */
    @Value("${gpt-sovits.auto-detect-text-lang:true}")
    private boolean autoDetectTextLang;

    /** 是否开启分桶处理（默认关闭：实测长文本会提前截断） */
    @Value("${gpt-sovits.split-bucket:false}")
    private boolean splitBucket;

    /** 语速系数（v5turbo 原生模型需要约 1.4 校准；v2Pro 权重保持 1.0） */
    @Value("${gpt-sovits.speed-factor:1.0}")
    private double speedFactor;

    /** 是否启用合成缓存（同一角色 + 同一文本复用已合成音频） */
    @Value("${gpt-sovits.cache-enabled:true}")
    private boolean cacheEnabled;

    /** 单次合成最大字数；超过则按句切分再拼接。运行时由 TtsAudioUtil 钳制到有效安全上限。 */
    @Value("${gpt-sovits.chunk-max-chars:120}")
    private int chunkMaxChars;

    /**
     * 每次合成前都重载 GSV 权重。默认开启：DSH 朗读插件等其它客户端可能直连同一 GSV 实例，
     * 它们切换角色后本进程缓存的 loadedCharacter 会陈旧，跳过设置权重就会用错音色。
     * 独占 GSV 的部署可设为 false 恢复「同角色连续请求只切一次」的性能优化。
     */
    @Value("${gpt-sovits.force-weight-reload:true}")
    private boolean forceWeightReload = true;

    /**
     * 跨进程协调：qq 后端与 DSH 朗读插件共用同一 GSV 实例时，把“切权重 → 合成”
     * 作为整体串行，并通过共享状态文件避免同一角色重复加载。默认开启；独占部署可关。
     */
    @Value("${gpt-sovits.cross-client-lock-enabled:true}")
    private boolean crossClientLockEnabled = true;

    @Value("${gpt-sovits.cross-client-lock-dir:}")
    private String crossClientLockDir = "";

    @Value("${gpt-sovits.cross-client-lock-timeout-ms:60000}")
    private long crossClientLockTimeoutMs = 60000L;

    @Value("${gpt-sovits.cross-client-lock-stale-ms:60000}")
    private long crossClientLockStaleMs = 60000L;

    @Value("${gpt-sovits.cross-client-lock-heartbeat-ms:5000}")
    private long crossClientLockHeartbeatMs = 5000L;

    /** 分片之间的静音间隔（毫秒），0 表示不留间隔 */
    @Value("${gpt-sovits.fragment-interval-ms:120}")
    private int fragmentIntervalMs;

    /**
     * 单端点排队上限（毫秒）。同一角色落到同一端点串行推理，请求数超过实例承载能力后
     * 会堆在该端点的锁上；锁本身没有超时，排在后面的请求会一直等到前面全部跑完
     * （一个 10s 的合成就把后面 10 个请求拖成 100s）。超过这里设的上限直接失败，
     * 让前端收到明确错误，而不是无限期挂着。
     */
    @Value("${gpt-sovits.queue-timeout-ms:60000}")
    private long queueTimeoutMs;

    @Autowired
    private ProcessManager processManager;

    /** 业务指标（TTS 排队/合成耗时）；单测手工 new 时为 null，埋点自动跳过 */
    @Autowired(required = false)
    private com.qqai.metrics.MetricsRecorder metrics;

    @Autowired
    private GptSovitsConfig gptSovitsConfig;

    /**
     * 长耗时推理专用客户端（连接 10s / 读取 5min，见 HttpClientConfig）。
     * 语音合成属重推理，等待时间放宽但仍有上界；共享实例，服务内不得 close。
     */
    @Autowired
    @org.springframework.beans.factory.annotation.Qualifier("longRunningHttpClient")
    private CloseableHttpClient httpClient;

    private final ObjectMapper objectMapper = new ObjectMapper();

    /** 当前已加载的角色名（GPT-SoVITS 全局状态，同一时刻只有一个角色生效） */
    private volatile String currentCharacter = null;

    /** 用户级角色选择（userId -> 角色名），切换时按用户记录 */
    private final Map<Long, String> userCharacterMap = new ConcurrentHashMap<>();

    @PostConstruct
    public void init() {
        buildEndpoints();
        // 不在启动时立即切换模型（GPT-SoVITS 可能还没启动）
        // 仅记录默认角色，首次 TTS 请求时按需切换
        String def = gptSovitsConfig.getDefaultCharacter();
        if (def != null && gptSovitsConfig.findCharacter(def) != null) {
            currentCharacter = def;
            log.info("GPT-SoVITS 默认角色: {}", def);
        }
    }

    /**
     * 按 api-urls 建端点池，并把配置里的角色按顺序轮转分配到端点。
     * 单端点时角色全部映射到 0，行为与旧的全局串行一致。
     */
    private void buildEndpoints() {
        List<String> urls = new ArrayList<>();
        String raw = gptSovitsApiUrls;
        if (raw != null && !raw.isBlank()) {
            for (String part : raw.split(",")) {
                String u = part.trim();
                if (!u.isEmpty()) {
                    urls.add(u.endsWith("/") ? u.substring(0, u.length() - 1) : u);
                }
            }
        }
        if (urls.isEmpty() && gptSovitsApiUrl != null && !gptSovitsApiUrl.isBlank()) {
            String u = gptSovitsApiUrl.trim();
            urls.add(u.endsWith("/") ? u.substring(0, u.length() - 1) : u);
        }
        if (urls.isEmpty()) {
            throw new IllegalStateException("gpt-sovits.api-url / api-urls 均未配置，无法初始化 TTS 端点池");
        }
        endpoints.clear();
        Path coordinationDir = null;
        if (crossClientLockEnabled) {
            coordinationDir = resolveCoordinationDir();
            try {
                Files.createDirectories(coordinationDir);
            } catch (IOException e) {
                throw new IllegalStateException("无法创建 GSV 跨客户端协调目录: " + coordinationDir, e);
            }
        }
        for (String u : urls) {
            GsvCrossProcessCoordinator coordinator = coordinationDir == null ? null
                    : new GsvCrossProcessCoordinator(
                            coordinationDir, u, "qq-ai-assistant",
                            crossClientLockStaleMs, crossClientLockHeartbeatMs);
            endpoints.add(new TtsEndpoint(u, coordinator));
        }
        characterEndpointIndex.clear();
        List<CharacterConfig> chars = gptSovitsConfig.getCharacters();
        for (int i = 0; i < chars.size(); i++) {
            characterEndpointIndex.put(chars.get(i).getName(), i % endpoints.size());
        }
        log.info("TTS 端点池: {}（角色按顺序轮转分配：{}）", urls,
                endpoints.size() == 1 ? "单端点=全局串行" : characterEndpointIndex);
        if (coordinationDir != null) {
            log.info("TTS 跨客户端协调目录: {}", coordinationDir);
        }
    }

    private Path resolveCoordinationDir() {
        String configured = crossClientLockDir == null ? "" : crossClientLockDir.trim();
        if (!configured.isEmpty()) {
            return Path.of(configured).toAbsolutePath().normalize();
        }
        String modelRoot = gptSovitsConfig == null ? null : gptSovitsConfig.getModelRoot();
        if (modelRoot == null || modelRoot.isBlank()) {
            throw new IllegalStateException("启用 GSV 跨客户端锁时必须配置 model-root 或 cross-client-lock-dir");
        }
        return Path.of(modelRoot).resolve(".gsv-coordination").toAbsolutePath().normalize();
    }

    /** 角色 → 端点：已配置角色用 init 时的固定分配，未知角色按哈希兜底 */
    TtsEndpoint endpointFor(String character) {
        if (endpoints.isEmpty()) {
            buildEndpoints();
        }
        Integer idx = character == null ? null : characterEndpointIndex.get(character);
        if (idx == null) {
            idx = Math.floorMod(character == null ? 0 : character.hashCode(), endpoints.size());
        }
        return endpoints.get(idx % endpoints.size());
    }

    /** 诊断用：每个端点当前加载的角色与切换次数 */
    public List<Map<String, Object>> endpointStatus() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (TtsEndpoint ep : endpoints) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("baseUrl", ep.baseUrl);
            item.put("loadedCharacter", ep.loadedCharacter);
            item.put("switches", ep.switches.get());
            if (ep.coordinator != null) {
                item.put("coordinationLock", ep.coordinator.lockDir().toString());
                item.put("sharedLoadedCharacter", ep.coordinator.readState()
                        .map(GsvCrossProcessCoordinator.SharedState::character)
                        .orElse(null));
            }
            out.add(item);
        }
        return out;
    }

    /**
     * 获取可用角色列表
     */
    public List<Map<String, String>> listCharacters() {
        List<Map<String, String>> result = new ArrayList<>();
        for (CharacterConfig c : gptSovitsConfig.getCharacters()) {
            Map<String, String> item = new LinkedHashMap<>();
            item.put("name", c.getName());
            item.put("label", c.getLabel());
            result.add(item);
        }
        return result;
    }

    /**
     * 获取当前默认/已加载的角色名
     */
    public String getCurrentCharacter() {
        return currentCharacter;
    }

    /**
     * 获取用户选择的角色（fallback 到全局默认）
     */
    public String getUserCharacter(Long userId) {
        if (userId != null) {
            String userChar = userCharacterMap.get(userId);
            if (userChar != null) return userChar;
        }
        return currentCharacter;
    }

    /**
     * 切换 GPT-SoVITS 全局模型权重到指定角色
     * 注意：GPT-SoVITS API 的 /set_gpt_weights 和 /set_sovits_weights 是全局状态的，
     * 切换会影响所有并发请求。当前实现按用户记录选择，实际合成时用全局状态。
     */
    public String switchCharacter(String characterName) throws Exception {
        TtsEndpoint ep = endpointFor(characterName);
        ep.lock.lock();
        try (GsvCrossProcessCoordinator.Lease ignored = acquireCrossClientLease(ep, characterName)) {
            ensureWeightsOn(ep, characterName, false);
            return characterName;
        } finally {
            ep.lock.unlock();
        }
    }

    /**
     * 把某个端点的权重切到指定角色；**调用方必须持有该端点的锁**。
     */
    private boolean ensureWeightsOn(TtsEndpoint ep, String characterName, boolean forceReload) throws Exception {
        if (characterName == null || characterName.isBlank()) {
            return false;
        }
        CharacterConfig cc = gptSovitsConfig.findCharacter(characterName);
        if (cc == null) {
            throw new IllegalArgumentException("未知角色: " + characterName);
        }

        String gptFullPath = modelPath(cc.getGptPath());
        String sovitsFullPath = modelPath(cc.getSovitsPath());
        boolean alreadyLoaded;
        if (forceWeightReload || forceReload) {
            alreadyLoaded = false;
        } else if (ep.coordinator != null) {
            // 协调开启时以共享状态为准：另一客户端可能已经切走，不能只看本进程记忆。
            alreadyLoaded = ep.coordinator.readState()
                    .map(state -> characterName.equals(state.character())
                            && gptFullPath.equals(state.gptPath())
                            && sovitsFullPath.equals(state.sovitsPath()))
                    .orElse(false);
        } else {
            alreadyLoaded = characterName.equals(ep.loadedCharacter);
        }

        if (alreadyLoaded) {
            ep.loadedCharacter = characterName;
            log.debug("端点 {} 已是角色 {}，跳过切换", ep.baseUrl, characterName);
            return true;
        }

        ep.loadedCharacter = null;
        callSetWeights(ep.baseUrl + "/set_gpt_weights", gptFullPath);
        callSetWeights(ep.baseUrl + "/set_sovits_weights", sovitsFullPath);

        if (ep.coordinator != null) {
            try {
                ep.coordinator.writeState(characterName, gptFullPath, sovitsFullPath);
            } catch (IOException e) {
                ep.loadedCharacter = null;
                try {
                    ep.coordinator.clearState();
                } catch (IOException clearError) {
                    e.addSuppressed(clearError);
                }
                throw new IOException("写入 GSV 共享权重状态失败，已中止本轮请求: " + e.getMessage(), e);
            }
        }
        ep.loadedCharacter = characterName;
        ep.switches.incrementAndGet();
        currentCharacter = characterName;
        log.info("GPT-SoVITS 角色已切换: {} @ {} (GPT={}, SoVITS={})",
                characterName, ep.baseUrl, cc.getGptPath(), cc.getSovitsPath());
        return false;
    }

    private String modelPath(String relative) {
        if (relative == null) return "";
        String normalized = relative.replace('\\', '/');
        if (normalized.matches("^(?:[A-Za-z]:/|/).*")) {
            return normalized;
        }
        String root = gptSovitsConfig.getModelRoot().replace('\\', '/');
        while (root.endsWith("/")) {
            root = root.substring(0, root.length() - 1);
        }
        while (normalized.startsWith("/")) {
            normalized = normalized.substring(1);
        }
        return root + "/" + normalized;
    }

    private GsvCrossProcessCoordinator.Lease acquireCrossClientLease(
            TtsEndpoint ep, String characterName) throws IOException {
        if (ep.coordinator == null) {
            return null;
        }
        try {
            return ep.coordinator.acquire(crossClientLockTimeoutMs);
        } catch (IllegalStateException e) {
            throw new IllegalStateException("共享 GSV 端点繁忙（角色 " + characterName + " @ " + ep.baseUrl
                    + "，" + e.getMessage() + "）", e);
        } catch (IOException e) {
            throw new IOException("获取共享 GSV 锁失败（角色 " + characterName + " @ "
                    + ep.baseUrl + "）: " + e.getMessage(), e);
        }
    }

    /**
     * 为指定用户设置角色偏好（切换全局模型 + 记录用户选择）
     */
    public String setCharacterForUser(Long userId, String characterName) throws Exception {
        switchCharacter(characterName);
        if (userId != null) {
            userCharacterMap.put(userId, characterName);
        }
        return characterName;
    }

    private void callSetWeights(String url, String weightsPath) throws Exception {
        String fullUrl = url + "?weights_path=" + URLEncoder.encode(weightsPath, StandardCharsets.UTF_8);
        HttpGet httpGet = new HttpGet(fullUrl);
        try (CloseableHttpResponse resp = httpClient.execute(httpGet)) {
            int code = resp.getCode();
            if (code != 200) {
                String body = new String(resp.getEntity().getContent().readAllBytes(), StandardCharsets.UTF_8);
                throw new IOException("切换权重失败 HTTP " + code + ": " + body);
            }
        }
    }

    /**
     * 调用 GPT-SoVITS 生成语音并保存到本地，返回前端可访问的相对 URL
     * @param text 合成文本
     * @param userId 用户ID
     * @param characterName 指定角色名（null 则用用户偏好/默认）
     */
    public String generateVoice(String text, Long userId, String characterName) throws Exception {
        // 角色先解析出来再定点：端点由角色固定分配，同角色永远落到同一端点，
        // 因此「同角色串行、异角色并行」；单端点时退化为原来的全局串行。
        String targetChar = characterName;
        if (targetChar == null || targetChar.isBlank()) {
            targetChar = getUserCharacter(userId);
        }
        TtsEndpoint ep = endpointFor(targetChar);
        if (!awaitEndpoint(ep, targetChar)) {
            throw new IllegalStateException("TTS 端点繁忙（角色 " + targetChar + " @ " + ep.baseUrl
                    + " 排队超过 " + queueTimeoutMs + "ms），请稍后重试");
        }
        com.qqai.metrics.MetricsRecorder m = this.metrics;
        io.micrometer.core.instrument.Timer.Sample synthSample = m == null ? null : m.start();
        String synthResult = "error";
        try {
            try (GsvCrossProcessCoordinator.Lease ignored = acquireCrossClientLease(ep, targetChar)) {
                // 「跳过切换」建立在本端点或共享状态文件的记忆上。GSV 可能在背后重启：
                // 先失败再清空记忆、强制重切一次权重，避免继续用陈旧判断。
                boolean skippedSwitch = false;
                try {
                    skippedSwitch = ensureWeightsOn(ep, targetChar, false);
                    String voice = generateVoiceLocked(text, userId, targetChar, ep);
                    synthResult = "ok";
                    return voice;
                } catch (Exception first) {
                    if (!skippedSwitch) {
                        throw first;
                    }
                    log.warn("TTS 合成在疑似陈旧的权重记忆上失败（角色={} @ {}），清空记忆并强制切换后重试一次: {}",
                            targetChar, ep.baseUrl, first.toString());
                    ep.loadedCharacter = null;
                    if (ep.coordinator != null) {
                        try {
                            ep.coordinator.clearState();
                        } catch (IOException e) {
                            log.debug("清理陈旧 GSV 共享状态失败: {}", e.getMessage());
                        }
                    }
                    try {
                        ensureWeightsOn(ep, targetChar, true);
                        String voice = generateVoiceLocked(text, userId, targetChar, ep);
                        synthResult = "ok";
                        return voice;
                    } catch (Exception second) {
                        second.addSuppressed(first);
                        throw second;
                    }
                }
            }
        } finally {
            ep.lock.unlock();
            if (m != null) {
                m.stop(synthSample, "qqai.tts.synthesize", synthResult);
            }
        }
    }

    /**
     * 清空所有端点的「已加载角色」记忆，让下一次请求强制重新 set_gpt_weights/set_sovits_weights。
     *
     * <p>用于实例在背后被重启、而后端无法感知的场景（GPT-SoVITS 没有「当前权重」查询接口）：
     * 运维重启实例后调一次这里，不必重启后端。返回被清空记忆的端点数。</p>
     */
    public int resetEndpointMemory() {
        int cleared = 0;
        for (TtsEndpoint ep : endpoints) {
            ep.lock.lock();
            try (GsvCrossProcessCoordinator.Lease ignored = acquireCrossClientLease(ep, "(reset)")) {
                boolean hadMemory = ep.loadedCharacter != null
                        || (ep.coordinator != null && ep.coordinator.hasState());
                if (ep.coordinator != null) {
                    ep.coordinator.clearState();
                }
                if (hadMemory) {
                    ep.loadedCharacter = null;
                    cleared++;
                }
            } catch (IOException e) {
                throw new IllegalStateException("清空 GSV 端点记忆失败: " + e.getMessage(), e);
            } finally {
                ep.lock.unlock();
            }
        }
        log.info("TTS 端点记忆已清空: {} 个端点（下次请求将强制重新切换权重）", cleared);
        return cleared;
    }

    /**
     * 在端点队列里等一个位置：拿不到返回 false（调用方抛错），拿到则由调用方负责解锁。
     *
     * <p>不能再用裸 {@code lock()}：同角色请求全部排在同一端点上，锁没有超时，
     * 一旦上游一次性发十几个朗读请求，队尾要等到所有前序推理跑完（可长达数分钟），
     * 而 HTTP 客户端只约束单次调用、约束不了排队等待。这里给排队设上限，
     * 超时就快速失败并保持队列不继续膨胀。</p>
     */
    private boolean awaitEndpoint(TtsEndpoint ep, String character) {
        com.qqai.metrics.MetricsRecorder m = this.metrics;
        io.micrometer.core.instrument.Timer.Sample sample = m == null ? null : m.start();
        boolean acquired = false;
        try {
            acquired = ep.lock.tryLock(queueTimeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS);
            if (!acquired) {
                log.warn("TTS 端点排队超时: 角色={} @ {}（上限 {}ms）", character, ep.baseUrl, queueTimeoutMs);
            }
            return acquired;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("TTS 排队被中断: 角色=" + character + " @" + ep.baseUrl, e);
        }
        finally {
            if (m != null) {
                m.stop(sample, "qqai.tts.queue", acquired ? "ok" : "timeout");
            }
        }
    }

    /**
     * generateVoice 的实际实现；**调用方必须持有端点 {@code ep} 的锁**（见该字段注释）。
     */
    private String generateVoiceLocked(String text, Long userId, String targetChar, TtsEndpoint ep) throws Exception {
        if (text == null || text.trim().isEmpty()) {
            throw new IllegalArgumentException("合成文本不能为空");
        }

        // 获取角色配置（用于参考音频和 prompt）
        CharacterConfig cc = gptSovitsConfig.findCharacter(targetChar);
        String useRefAudio = refAudioPath;
        String usePromptText = "";
        String usePromptLang = promptLang;
        // 每个角色可以有自己的合成语言：日文角色用 ja，中文角色用 zh。
        // 用全局 text-lang（默认 zh）会把日文当中文处理，音频明显变短、发音错乱。
        String useTextLang = textLang;
        if (cc != null) {
            useRefAudio = modelPath(cc.getRefAudio());
            usePromptText = cc.getPromptText() != null ? cc.getPromptText() : "";
            usePromptLang = cc.getPromptLang() != null ? cc.getPromptLang() : promptLang;
            if (cc.getTextLang() != null && !cc.getTextLang().isBlank()) {
                useTextLang = cc.getTextLang();
            }
        }

        // 清理文本：去除 emoji、特殊符号、Markdown 标记
        String cleanedText = cleanTextForTTS(text);
        if (cleanedText.trim().isEmpty()) {
            throw new IllegalArgumentException("清理后文本为空");
        }

        String fullText = cleanedText;
        String userIdStr = userId != null ? userId.toString() : "anonymous";
        String dateStr = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd"));
        File userDir = new File(outputDir, userIdStr);

        // 语言按输入文本判定，角色配置只作兜底：
        // 否则日文角色收到中文会被当成日文 G2P（实测 Eustia 中文只出 2.4s 且发音错乱）。
        if (autoDetectTextLang) {
            useTextLang = resolveTextLang(cleanedText, useTextLang);
        }

        // ---- 缓存：同一角色 + 同一文本只合成一次 ----
        // 文件按内容寻址，且放在该用户目录下，保证 MediaAccessFilter 的所有权校验仍成立
        // 缓存 key 必须包含「会改变音频的所有参数」：角色、权重文件、合成语言、语速。
        // 只按角色+文本做 key 会命中历史坏音频（例如修好 text_lang 后仍返回旧结果）。
        int effectiveChunkMaxChars = TtsAudioUtil.effectiveMaxChars(chunkMaxChars);
        String cacheKey = sha256Hex(String.join("|",
                targetChar == null ? "default" : targetChar,
                cc == null ? "" : String.valueOf(cc.getGptPath()),
                cc == null ? "" : String.valueOf(cc.getSovitsPath()),
                useTextLang, String.valueOf(speedFactor),
                String.valueOf(effectiveChunkMaxChars), String.valueOf(splitBucket), fullText));
        File cacheDir = new File(userDir, "cache");
        File cacheFile = new File(cacheDir, cacheKey + ".wav");
        if (cacheEnabled && cacheFile.isFile() && cacheFile.length() > 0) {
            log.info("TTS 命中缓存 key={} 字数={}", cacheKey.substring(0, 8), fullText.length());
            return "/uploads/tts/" + userIdStr + "/cache/" + cacheKey + ".wav";
        }

        // ---- 长文本分片：超过阈值才切，按句末标点切分，逐段合成后拼接 ----
        List<String> segments = TtsAudioUtil.splitIntoChunks(fullText, effectiveChunkMaxChars);
        List<byte[]> parts = new ArrayList<>(segments.size());
        for (int i = 0; i < segments.size(); i++) {
            if (segments.size() > 1) {
                log.info("TTS 合成片段 {}/{}（{} 字）", i + 1, segments.size(), segments.get(i).length());
            }
            parts.add(synthesize(ep.baseUrl, segments.get(i), useRefAudio, usePromptText, usePromptLang, useTextLang));
        }
        byte[] audio = parts.size() == 1 ? parts.get(0) : TtsAudioUtil.concatWav(parts, fragmentIntervalMs);

        // 缓存开启时统一按内容寻址存储并返回该 URL：
        // 同一文本第一次与后续调用拿到的是同一个地址，前端也能直接复用。
        if (cacheEnabled) {
            try {
                if (!cacheDir.exists()) {
                    ensureDir(cacheDir, "无法创建 TTS 缓存目录");
                }
                Files.write(cacheFile.toPath(), audio);
                return "/uploads/tts/" + userIdStr + "/cache/" + cacheKey + ".wav";
            } catch (Exception e) {
                log.warn("写入 TTS 缓存失败，回退为按日期存储: {}", e.getMessage());
            }
        }

        File dateDir = new File(userDir, dateStr);
        if (!dateDir.exists()) {
            ensureDir(dateDir, "无法创建 TTS 输出目录");
        }
        String fileName = UUID.randomUUID().toString() + ".wav";
        File outFile = new File(dateDir, fileName);
        Files.write(outFile.toPath(), audio);
        return "/uploads/tts/" + userIdStr + "/" + dateStr + "/" + fileName;
    }

    /**
     * 幂等建目录。
     *
     * <p>不要写成 {@code if (!dir.exists() && !dir.mkdirs()) throw}：两个并发请求同时看到
     * 「不存在」，其中一个 mkdirs 成功后，另一个的 mkdirs 返回 false 就被误判为失败
     * （端点池并行后这是必然触发的竞态，TtsEndpointPoolTest 起先就是这么挂的）。
     * {@link Files#createDirectories} 对「已存在」是容忍的。</p>
     */
    private static void ensureDir(File dir, String errorMessage) throws IOException {
        try {
            Files.createDirectories(dir.toPath());
        } catch (IOException e) {
            throw new IOException(errorMessage + ": " + dir.getAbsolutePath(), e);
        }
    }

    /**
     * 单段合成：调用 GPT-SoVITS /tts，返回 wav 字节（不分片、不落盘）。
     */
    private byte[] synthesize(String baseUrl, String text, String refAudio, String promptText,
                              String promptLangForRequest, String textLangForRequest) throws Exception {
        // 共享的长超时客户端：带连接/读取超时（原先 HttpClients.createDefault() 无超时，
        // 每次调用还会新建一个连接池且 close 掉，既无上界又浪费）
        HttpPost httpPost = new HttpPost(baseUrl + "/tts");
        httpPost.setHeader("Content-Type", "application/json");

        // 构建请求体 - 参考 GPT-SoVITS api_v2.py 的接口规范
        ObjectNode requestBody = objectMapper.createObjectNode();
        requestBody.put("text", text);
        requestBody.put("text_lang", textLangForRequest);
        requestBody.put("ref_audio_path", refAudio);
        // 训练好的模型传 prompt_text 帮助对齐音色
        requestBody.put("prompt_text", promptText);
        requestBody.put("prompt_lang", promptLangForRequest);
        requestBody.put("media_type", "wav");
        requestBody.put("streaming_mode", false);
        requestBody.put("speed_factor", speedFactor);
        requestBody.put("text_split_method", "cut0"); // 不切分文本
        // 分桶会把文本按长度切成桶并行推理；实测（2026-10-20）开启时长文本
        // 经常提前结束、音频明显短于文本，按用户要求默认关闭。
        requestBody.put("split_bucket", splitBucket);
        // 并行推理必须开启：实测关闭时合成会提前结束（同一句中文 3.08s → 1.84s）
        requestBody.put("parallel_infer", parallelInfer);
        requestBody.put("fragment_interval", 0.0); // 片段间不添加静音间隔

        httpPost.setEntity(new StringEntity(requestBody.toString(), StandardCharsets.UTF_8));

        try (CloseableHttpResponse response = httpClient.execute(httpPost)) {
            int statusCode = response.getCode();

            // 检查内容类型，如果返回的是 JSON 错误信息，读取并抛出
            if (statusCode != 200) {
                StringBuilder sb = new StringBuilder();
                try (InputStream is = response.getEntity().getContent()) {
                    byte[] buf = new byte[1024];
                    int len;
                    while ((len = is.read(buf)) != -1) {
                        sb.append(new String(buf, 0, len, "UTF-8"));
                    }
                }
                throw new IOException("GPT-SoVITS 返回错误 (HTTP " + statusCode + "): " + sb);
            }

            try (InputStream is = response.getEntity().getContent()) {
                return is.readAllBytes();
            }
        }
    }

    /**
     * 按输入文本推断合成语言。
     *
     * <p>规则：含假名（平假名/片假名）→ ja；无假名但含汉字 → zh；
     * 其它（纯英文/数字）→ 用角色配置的兜底语言。</p>
     *
     * <p>依据：日文句子几乎必含假名，中文句子不含假名，这条判据够用且可解释。</p>
     */
    String resolveTextLang(String text, String fallbackLang) {
        String base = (fallbackLang == null || fallbackLang.isBlank()) ? textLang : fallbackLang;
        if (text == null || text.isBlank()) {
            return base;
        }
        if (text.matches("(?s).*[\\u3040-\\u30ff\\u31f0-\\u31ff].*")) {
            return "ja";
        }
        if (text.matches("(?s).*[\\u4e00-\\u9fff].*")) {
            return "zh";
        }
        return base;
    }

    /** 内容寻址用的 SHA-256 十六进制（取前 32 位足够避免碰撞） */
    private static String sha256Hex(String input) throws Exception {
        java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-256");
        byte[] digest = md.digest(input.getBytes(StandardCharsets.UTF_8));
        StringBuilder sb = new StringBuilder();
        for (byte b : digest) {
            sb.append(String.format("%02x", b));
        }
        return sb.substring(0, 32);
    }

    private static final Pattern TTS_INLINE_CODE = Pattern.compile("`([^`\\n]+)`");
    private static final Pattern TTS_HTML_TAG = Pattern.compile(
            "</?[A-Za-z][A-Za-z0-9:-]*(?:\\s+[^<>]*?)?/?>");
    private static final Pattern TTS_INLINE_LINK = Pattern.compile("\\[([^]]+)]\\([^)]+\\)");
    /** Python 魔法方法等双下划线标识符；在 Markdown 强调符处理前当数据保护。 */
    private static final Pattern TTS_DUNDER_IDENTIFIER = Pattern.compile(
            "(?<![A-Za-z0-9_])__[A-Za-z][A-Za-z0-9_]*__(?![A-Za-z0-9_])");
    /** 裸 URL、Windows/POSIX 相对或绝对路径：标点属于数据，不能参与朗读标点归一。 */
    private static final Pattern TTS_DATA_TOKEN = Pattern.compile(
            "(?i)(?:https?|ftp)://[A-Za-z0-9._~:/?#@!$&'()*+,;=%-]+"
            + "|(?<![A-Za-z0-9_])[A-Za-z]:[\\\\/][A-Za-z0-9._~%@!$&'()+,;=\\-\\\\/]+"
            + "|[A-Za-z0-9._~%@!$&'()+,;=\\-]*[\\\\/][A-Za-z0-9._~%@!$&'()+,;=\\-\\\\/]+");

    /**
     * 清理文本用于 TTS 合成。
     *
     * <p>只有 Markdown 结构标记和普通朗读标点可以改写；行内代码、双下划线标识符、
     * URL、文件路径先存入私有区占位符，最后原样还原。不再全局删除 {@code _ *}，
     * 也不再把所有斜杠替换成「或」，否则 snake_case、公式、路径和版本号会被读错。</p>
     */
    String cleanTextForTTS(String text) {
        // 去除 Markdown 代码块（整块跳过是既有产品契约）
        String result = text.replaceAll("```[\\s\\S]*?```", "");
        // 行内代码在解码/标点归一前原样保护，连 &amp; 这类字面量也不参与正文实体解码。
        List<String> protectedData = new ArrayList<>();
        result = protectInlineCode(result, protectedData);
        // 正文 HTML 实体解码必须在标题/去符号前：否则 &#91; 会被切成 &91;。
        result = decodeHtmlEntities(result);
        // 只剥真实 HTML 标签，不能把 `a < b > c` 当标签整段吃掉。
        result = TTS_HTML_TAG.matcher(result).replaceAll("");
        // 去除 Markdown 链接，保留显示文本。
        result = TTS_INLINE_LINK.matcher(result).replaceAll("$1");
        // 去除 Markdown 目录标记 TOC（通常出现在开头）
        result = result.replaceAll("(?i)\\bTOC\\b", "");
        result = protectMatches(result, TTS_DUNDER_IDENTIFIER, protectedData);
        // 在冒号、斜杠、引号、括号归一前保护 URL / 路径 / 算术操作符 token。
        result = protectMatches(result, TTS_DATA_TOKEN, protectedData);
        // 去除行首 Markdown 标题标记（# ## ### 等）；C#、issue #123 等正文 # 保留。
        result = result.replaceAll("(?m)^[ \\t]{0,3}#{1,6}(?:[ \\t]+|$)", "");
        // 去除行首 Markdown 引用标记 >
        result = result.replaceAll("(?m)^[ \\t]{0,3}>+[ \\t]*", "");
        // 去除 Markdown 水平分割线
        result = result.replaceAll("(?m)^[-*_]{3,}\\s*$", "");
        // 只去掉成对、边界正确的 Markdown 强调符；标识符内部的 _ / * 与数学乘号保持原样。
        result = result.replaceAll("(?<![\\p{L}\\p{N}_])\\*\\*(?=\\S)(.+?)(?<=\\S)\\*\\*(?![\\p{L}\\p{N}_*])", "$1");
        result = result.replaceAll("(?<![\\p{L}\\p{N}_])__(?=\\S)(.+?)(?<=\\S)__(?![\\p{L}\\p{N}_])", "$1");
        result = result.replaceAll("(?<![\\p{L}\\p{N}*])\\*(?=[^\\s*])(.+?)(?<=[^\\s*])\\*(?![\\p{L}\\p{N}*])", "$1");
        result = result.replaceAll("(?<![\\p{L}\\p{N}_])_(?=[^\\s_])(.+?)(?<=[^\\s_])_(?![\\p{L}\\p{N}_])", "$1");
        // 去除 Markdown 表格分隔符
        result = result.replaceAll("\\|", "，");

        // 按行处理：去除每行开头的列表标记，并将每行转为自然语句
        String[] lines = result.split("\\n");
        StringBuilder sb = new StringBuilder();
        for (String line : lines) {
            String trimmed = line.trim();
            // 去除行首列表标记：- * • 等
            trimmed = trimmed.replaceAll("^[\\-\\*•▪▫◦]\\s+", "");
            // 去除行首数字列表标记：1. 2. 3. 或 1) 2) 3)
            trimmed = trimmed.replaceAll("^\\d+[.)、]\\s*", "");
            // 去除行首括号编号 （1） (1) 【1】 等
            trimmed = trimmed.replaceAll("^[（(【\\[]\\s*\\d+\\s*[）)】\\]]\\s*", "");
            if (!trimmed.isEmpty()) {
                if (sb.length() > 0) {
                    sb.append("。");
                }
                sb.append(trimmed);
            }
        }
        result = sb.toString();

        // 去除文本中间的数字列表标记（如 " 1. " " 2. " 等，空格分隔非换行）
        result = result.replaceAll("\\s+\\d+\\.\\s+", "，");
        // 去除文本中间的破折号列表标记（如 " - "）
        result = result.replaceAll("\\s+[\\-•▪▫◦]\\s+", "，");

        // 项目符号（- * +）在句中出现时必须去掉：GPT-SoVITS 会把 '-' 读成「减」
        // （线上日志实证：'群聊速览，- 近期主题' → 前端处理后成 '群聊速览,减近期主题'）
        result = result.replaceAll("(?m)^\\s*[-*+]\\s+", "");
        result = result.replaceAll("([，。！？；：,])\\s*[-*+]\\s+", "$1");
        // 去除引号（TTS 会把引号读成停顿或杂音；英文直引号/中文弯引号都要去）
        result = result.replaceAll("[\"'\u201C\u201D\u2018\u2019]", "");
        // 项目符号 · 转为逗号（比直接删掉更保停顿）
        result = result.replace("·", "，");
        // 工具调用信封残留（<toolcall…>、被去符号后只剩 toolcall 开头的形态）：
        // 不清掉会被读成 "toolcall"
        result = result.replaceAll("(?i)</?(?:tool_?call|function_call)[^>]*>", "");
        result = result.replaceAll("(?i)^\\s*(?:tool_?call|function_call)\\b[\\s:：-]*", "");
        // 去除各类括号，保留内容
        result = result.replaceAll("[【】「」『』《》\\[\\]（）()]", "");
        // 不再把斜杠全局替换为「或」：URL、路径、a/b 数学语义需要保留。

        // ---- 标点符号统一：转为适合 TTS 的自然断句 ----
        // 顿号、分号 → 逗号（顿号会导致 TTS 断句过碎）
        result = result.replace("、", "，");
        result = result.replace(";", "，");
        result = result.replace("；", "，");
        // 冒号 → 逗号（冒号会导致 TTS 停顿过长或断句异常）
        result = result.replace(":", "，");
        result = result.replace("：", "，");
        // 连续问号/感叹号 → 单个（避免 TTS 语调过于夸张）
        result = result.replaceAll("[？?]{2,}", "？");
        result = result.replaceAll("[！!]{2,}", "！");
        // 省略号统一
        result = result.replaceAll("……+", "……");
        result = result.replaceAll("\\.{3,}", "……");
        // 多个连续逗号 → 单个逗号
        result = result.replaceAll("[，,]{2,}", "，");
        // 「。，」「！，」「？，」这类连用：去掉后面的逗号（否则 TTS 会在句末多停一拍）
        result = result.replaceAll("([。！？；])[，、]", "$1");
        // 「，。」这类反序连用：保留句号
        result = result.replaceAll("[，、]([。！？；])", "$1");
        // 破折号 → 逗号
        result = result.replace("——", "，");
        result = result.replace("—", "，");

        // 去除 emoji 和特殊符号
        result = result.replaceAll("[\\x{1F000}-\\x{1FFFF}\\x{2600}-\\x{27BF}\\x{FE00}-\\x{FE0F}\\x{1F900}-\\x{1F9FF}\\x{2702}-\\x{27B0}\\x{1F100}-\\x{1F1FF}\\x{1F200}-\\x{1F2FF}\\x{2B00}-\\x{2BFF}]", "");
        // 去除特殊装饰符号
        result = result.replaceAll("[§¶†‡•◦▪▫►◀▲▼◆◇★☆※✦✧✩✪♬♫♪]", "");
        // 去除开头的标点符号
        result = result.replaceAll("^[\\s。，,.;:、！!？?·.·-]+", "");
        // 合并多余空格
        result = result.replaceAll("[\\t ]+", " ");
        // 合并连续句号
        result = result.replaceAll("[。]{2,}", "。");
        // 去除句末多余的逗号
        result = result.replaceAll("，+$", "。");
        result = result.trim();
        return restoreProtected(result, protectedData);
    }

    private static String protectInlineCode(String input, List<String> out) {
        Matcher m = TTS_INLINE_CODE.matcher(input);
        StringBuilder sb = new StringBuilder();
        while (m.find()) {
            out.add(m.group(1));
            m.appendReplacement(sb, Matcher.quoteReplacement(tokenFor(out.size() - 1)));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    private static String protectMatches(String input, Pattern pattern, List<String> out) {
        Matcher m = pattern.matcher(input);
        StringBuilder sb = new StringBuilder();
        while (m.find()) {
            out.add(m.group());
            m.appendReplacement(sb, Matcher.quoteReplacement(tokenFor(out.size() - 1)));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    private static String tokenFor(int index) {
        return "\uE100" + index + "\uE101";
    }

    private static String restoreProtected(String input, List<String> data) {
        Matcher m = Pattern.compile("\uE100(\\d+)\uE101").matcher(input);
        StringBuilder sb = new StringBuilder();
        while (m.find()) {
            int index = Integer.parseInt(m.group(1));
            m.appendReplacement(sb, Matcher.quoteReplacement(data.get(index)));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    /**
     * 解码常见 HTML 实体（数字实体 + 少量命名实体）。
     * 消息内容来自 Web 渲染链路，常带 &#91;TOC&#93; 这类残留。
     */
    private String decodeHtmlEntities(String text) {
        String decoded = text
                .replace("&amp;", "&")
                .replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&quot;", "\"")
                .replace("&apos;", "'")
                .replace("&nbsp;", " ");
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("&#(\\d+);").matcher(decoded);
        StringBuilder sb = new StringBuilder();
        while (m.find()) {
            int cp = Integer.parseInt(m.group(1));
            m.appendReplacement(sb, java.util.regex.Matcher.quoteReplacement(String.valueOf((char) cp)));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    @Autowired
    private com.qqai.component.ComponentOrchestrator componentOrchestrator;



}
