package com.qqai.im.official;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.qqai.capability.im.ImSendResult;
import com.qqai.exception.BizException;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import com.qqai.service.ImChannelService;
import com.qqai.service.UserOfficialBotService;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.*;

/**
 * QQ 官方机器人最小网关：access_token + WebSocket + 群文本消息。
 *
 * <p>只在当前渠道为 official 且 AppID/AppSecret 已配置时启动。
 * 覆盖群文本、群富媒体（图片/语音/文件）的上传与发送、被动回复窗口与主动消息本地频控；
 * 可主动撤回已发送的群文字，不处理其他成员的撤回事件。</p>
 */
@Service
public class OfficialBotGateway {

    private static final Logger log = LoggerFactory.getLogger(OfficialBotGateway.class);
    private static final String API = "https://api.bot.qq.com";
    private static final int INTENTS_GROUP_AND_C2C = 1 << 25;

    private final ImChannelService channelService;
    private final UserOfficialBotService userBots;
    private final OfficialMessageIngestService ingestService;
    private final OfficialBotIdentity identity;
    private final com.qqai.service.OfficialBindingService bindingService;
    private final org.springframework.beans.factory.ObjectProvider<com.qqai.service.GroupService> groupServiceProvider;
    private final OfficialMessagingPolicy messagingPolicy;
    private final org.springframework.beans.factory.ObjectProvider<com.qqai.service.MessageService> messageServiceProvider;
    private final ObjectMapper mapper = new ObjectMapper();

    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(15))
            .build();

    private final Object tokenLock = new Object();
    private volatile String accessToken = "";
    private volatile long tokenExpiresAtMs = 0;

    private volatile boolean running;
    private volatile boolean online;
    private volatile String botId = "";
    private volatile String appId = "";
    private volatile Long ownerId;
    @Autowired private ObjectProvider<OfficialDirectService> direct;
    private volatile String appSecret = "";
    private volatile String configuredBotName = "QQ 官方机器人";
    private volatile String cachedGatewayUrl = "";
    private volatile long gatewayUrlFetchedAtMs = 0;
    private volatile long gatewayCooldownUntilMs = 0;
    private final Map<String, String> groupNameCache = new ConcurrentHashMap<>();
    private final Map<String, Long> groupNameCacheAt = new ConcurrentHashMap<>();
    private volatile WebSocket socket;
    private volatile int lastSeq;
    /** 上次 READY 下发的 session_id；非空时重连优先 Resume，避免断线期间事件丢失。 */
    private volatile String sessionId = "";
    private volatile java.util.concurrent.ScheduledFuture<?> resumeFallback;
    private volatile long heartbeatIntervalMs = 45000;
    private ScheduledExecutorService heartbeatExecutor;
    private CompletableFuture<Void> worker;

    public OfficialBotGateway(ImChannelService channelService, UserOfficialBotService userBots,
                              OfficialMessageIngestService ingestService, OfficialBotIdentity identity,
                              com.qqai.service.OfficialBindingService bindingService,
                              org.springframework.beans.factory.ObjectProvider<com.qqai.service.GroupService> groupServiceProvider,
                              OfficialMessagingPolicy messagingPolicy,
                              org.springframework.beans.factory.ObjectProvider<com.qqai.service.MessageService> messageServiceProvider) {
        this.channelService = channelService;
        this.userBots = userBots;
        this.ingestService = ingestService;
        this.identity = identity;
        this.bindingService = bindingService;
        this.groupServiceProvider = groupServiceProvider;
        this.messagingPolicy = messagingPolicy;
        this.messageServiceProvider = messageServiceProvider;
    }

    @PostConstruct
    public void startIfNeeded() {
        if (channelService.currentProvider() != ImChannelService.Provider.OFFICIAL) {
            log.info("官方机器人网关未启动（当前渠道 {}）", channelService.currentProvider().key());
            return;
        }
        var active = userBots.active().orElse(null);
        if (active == null) {
            log.warn("官方机器人网关未启动：没有用户启用官方机器人配置");
            return;
        }
        this.appId = active.getAppId();
        this.ownerId = active.getUserId();
        // 库里是加密值，必须经 service 解密后再用于换取 access_token
        this.appSecret = userBots.appSecret();
        this.configuredBotName = active.getBotName() == null || active.getBotName().isBlank()
                ? "QQ 官方机器人" : active.getBotName();
        running = true;
        worker = CompletableFuture.runAsync(this::connectLoop);
        log.info("官方机器人网关启动中 appId={} ownerUserId={}", appId, active.getUserId());
    }

    @PreDestroy
    public void stop() {
        running = false;
        online = false;
        cancelResumeFallback();
        stopHeartbeat();
        WebSocket ws = socket;
        if (ws != null) {
            try { ws.sendClose(WebSocket.NORMAL_CLOSURE, "shutdown").get(3, TimeUnit.SECONDS); } catch (Exception ignored) {}
            ws.abort();
        }
    }

    public boolean isOnline() { return online; }

    /** 只检查已连接的身份，不发测试消息。切换所有者或 AppID 后旧连接不能再处理群事件。 */
    public boolean connectedToActiveBot() {
        return online && userBots.active().map(bot -> connected(bot.getUserId(), bot.getAppId())).orElse(false);
    }

    public void stopIfBotChanged() {
        if (running && userBots.active().filter(bot -> bot.getUserId().equals(ownerId)
                && appId.equals(bot.getAppId())).isEmpty()) stop();
    }

    public boolean connected(Long owner, String app) {
        return online && owner != null && owner.equals(ownerId) && appId.equals(app);
    }

    String postDirect(OfficialDialog dialog, boolean upload, ObjectNode body) {
        if (!connected(dialog.ownerId, dialog.appId)) throw new BizException(409, "机器人离线或配置已切换");
        if (!dialog.peer.matches("[A-Za-z0-9_-]{1,128}")) throw new BizException(400, "无效联系人");
        try {
            URI uri = URI.create(API + "/v2/users/" + dialog.peer + (upload ? "/files" : "/messages"));
            HttpRequest req = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(30))
                    .header("Authorization", "QQBot " + getAccessToken())
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(body))).build();
            var resp = http.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (resp.statusCode() / 100 == 2) {
                JsonNode result = mapper.readTree(resp.body());
                if (result != null && result.path("code").asInt() == 0 && result.path("err_code").asInt() == 0) {
                    String receipt = result.path(upload ? "file_info" : "id").asText("");
                    if (!receipt.isBlank()) return receipt;
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            log.warn("官方私聊请求异常 类型={}", e.getClass().getSimpleName());
        }
        throw new BizException(502, upload ? "QQ 未确认媒体上传，请检查文件类型和大小" : "QQ 未确认发送，请核对消息状态、权限和额度");
    }
    public String botId() { return botId; }

    /** 优先返回 QQ 平台上的真实昵称（READY 下发），否则回退到用户配置的名字。 */
    public String botName() { return identity.displayName(configuredBotName); }

    private void connectLoop() {
        long backoff = 3000;
        while (running) {
            try {
                String token = getAccessToken();
                if (token == null || token.isBlank()) throw new IllegalStateException("access_token 获取失败");
                String gatewayUrl = getGatewayUrl(token);
                if (gatewayUrl == null || gatewayUrl.isBlank()) throw new IllegalStateException("gateway 地址为空");

                CountDownLatch closed = new CountDownLatch(1);
                this.socket = http.newWebSocketBuilder()
                        .connectTimeout(Duration.ofSeconds(20))
                        .buildAsync(URI.create(gatewayUrl), new Listener(closed))
                        .get(25, TimeUnit.SECONDS);
                if (!running) {
                    socket.abort();
                    break;
                }
                log.info("官方机器人 WebSocket 已连接 {}", gatewayUrl);
                closed.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            } catch (Exception e) {
                log.warn("官方机器人 WebSocket 连接失败: {}", e.getMessage());
            } finally {
                online = false;
                stopHeartbeat();
            }
            if (!running) break;
            try {
                Thread.sleep(backoff);
                backoff = Math.min(backoff * 2, 60_000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
    }

    private String getAccessToken() {
        long now = System.currentTimeMillis();
        String current = accessToken;
        if (current != null && !current.isBlank() && now < tokenExpiresAtMs - 60_000) {
            return current;
        }
        synchronized (tokenLock) {
            now = System.currentTimeMillis();
            if (accessToken != null && !accessToken.isBlank() && now < tokenExpiresAtMs - 60_000) {
                return accessToken;
            }
            try {
                ObjectNode body = mapper.createObjectNode();
                body.put("appId", appId);
                body.put("clientSecret", appSecret);
                HttpRequest req = HttpRequest.newBuilder(URI.create(API + "/app/getAppAccessToken"))
                        .timeout(Duration.ofSeconds(20))
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(body), StandardCharsets.UTF_8))
                        .build();
                HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
                JsonNode json = mapper.readTree(resp.body());
                String token = json.path("access_token").asText("");
                if (token.isBlank()) {
                    log.error("官方机器人 access_token 失败 code={} message={}", json.path("code").asInt(), json.path("message").asText());
                    return null;
                }
                long expires = json.path("expires_in").asLong(7200);
                accessToken = token;
                tokenExpiresAtMs = System.currentTimeMillis() + expires * 1000;
                return token;
            } catch (Exception e) {
                log.warn("官方机器人 access_token 请求异常: {}", e.getMessage());
                return null;
            }
        }
    }

    private String getGatewayUrl(String token) {
        long now = System.currentTimeMillis();
        if (!cachedGatewayUrl.isBlank() && now - gatewayUrlFetchedAtMs < 10 * 60_000L) {
            return cachedGatewayUrl;
        }
        if (now < gatewayCooldownUntilMs) {
            if (!cachedGatewayUrl.isBlank()) return cachedGatewayUrl;
            log.warn("官方机器人 gateway 冷却中，剩余 {}s", (gatewayCooldownUntilMs - now) / 1000);
            return "";
        }
        try {
            // /gateway 是通用接入点（2 QPM / 10 QPM burst），/gateway/bot 更容易触发频控。
            HttpRequest req = HttpRequest.newBuilder(URI.create(API + "/gateway"))
                    .timeout(Duration.ofSeconds(20))
                    .header("Authorization", "QQBot " + token)
                    .GET().build();
            HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            String body = resp.body();
            JsonNode json = mapper.readTree(body);
            String url = json.path("url").asText("");
            if (!url.isBlank()) {
                cachedGatewayUrl = url;
                gatewayUrlFetchedAtMs = now;
                return url;
            }
            boolean rateLimited = resp.statusCode() == 429 || body.contains("频率限制") || body.contains("100017") || body.contains("40023001");
            if (rateLimited) {
                gatewayCooldownUntilMs = now + 60_000L;
                log.warn("官方机器人 gateway 触发频控，冷却 60s: {}", body.length() > 300 ? body.substring(0, 300) : body);
            } else {
                gatewayCooldownUntilMs = now + 15_000L;
                log.warn("官方机器人 gateway 返回无 url status={} body={}", resp.statusCode(), body.length() > 300 ? body.substring(0, 300) : body);
            }
            return !cachedGatewayUrl.isBlank() ? cachedGatewayUrl : "";
        } catch (Exception e) {
            log.warn("官方机器人 gateway 获取失败: {}", e.getMessage());
            return !cachedGatewayUrl.isBlank() ? cachedGatewayUrl : "";
        }
    }

    /** Resume：带上 session_id 与 lastSeq，官方会补发断线期间的事件。 */
    private void resume() {
        try {
            log.info("官方机器人发送 Resume session={} seq={}", shortId(sessionId), lastSeq);
            ObjectNode d = mapper.createObjectNode();
            d.put("token", "QQBot " + getAccessToken());
            d.put("session_id", sessionId);
            d.put("seq", lastSeq);
            ObjectNode payload = mapper.createObjectNode();
            payload.put("op", 6);
            payload.set("d", d);
            send(payload);
            scheduleResumeFallback();
        } catch (Exception e) {
            log.warn("官方机器人 Resume 失败，回退 Identify: {}", e.getMessage());
            identify();
        }
    }

    /** Resume 后 6 秒内没有 READY/RESUMED，说明 session 已失效，回退 Identify。 */
    private void scheduleResumeFallback() {
        cancelResumeFallback();
        try {
            resumeFallback = java.util.concurrent.Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "qq-official-resume-fallback");
                t.setDaemon(true);
                return t;
            }).schedule(() -> {
                if (running && !online) {
                    log.warn("官方机器人 Resume 超时，回退 Identify");
                    sessionId = "";
                    lastSeq = 0;
                    identify();
                }
            }, 6, TimeUnit.SECONDS);
        } catch (Exception e) {
            log.debug("Resume 兜底调度失败: {}", e.getMessage());
        }
    }

    private void cancelResumeFallback() {
        java.util.concurrent.ScheduledFuture<?> f = resumeFallback;
        if (f != null) {
            f.cancel(false);
            resumeFallback = null;
        }
    }

    private void identify() {
        try {
            log.info("官方机器人发送 Identify intents={}", INTENTS_GROUP_AND_C2C);
            ObjectNode d = mapper.createObjectNode();
            d.put("token", "QQBot " + getAccessToken());
            d.put("intents", INTENTS_GROUP_AND_C2C);
            ArrayNode shard = d.putArray("shard");
            shard.add(0);
            shard.add(1);
            ObjectNode props = d.putObject("properties");
            props.put("$os", "windows");
            props.put("$browser", "qqai");
            props.put("$device", "qqai");
            ObjectNode payload = mapper.createObjectNode();
            payload.put("op", 2);
            payload.set("d", d);
            send(payload);
        } catch (Exception e) {
            log.warn("官方机器人 Identify 失败: {}", e.getMessage());
        }
    }

    private void send(JsonNode payload) {
        WebSocket ws = socket;
        if (ws == null) return;
        try {
            ws.sendText(mapper.writeValueAsString(payload), true).get(5, TimeUnit.SECONDS);
            log.debug("官方机器人 WS 已发送 op={}", payload.path("op").asInt(-1));
        } catch (Exception e) {
            log.warn("官方机器人 WebSocket 发送失败: {}", e.getMessage());
        }
    }

    private void startHeartbeat(long interval) {
        stopHeartbeat();
        heartbeatIntervalMs = Math.max(5000, interval);
        heartbeatExecutor = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "qq-official-heartbeat");
            t.setDaemon(true);
            return t;
        });
        heartbeatExecutor.scheduleAtFixedRate(() -> {
            if (!running || socket == null) return;
            ObjectNode p = mapper.createObjectNode();
            p.put("op", 1);
            if (lastSeq > 0) p.put("d", lastSeq); else p.putNull("d");
            send(p);
        }, heartbeatIntervalMs, heartbeatIntervalMs, TimeUnit.MILLISECONDS);
    }

    private void stopHeartbeat() {
        if (heartbeatExecutor != null) {
            heartbeatExecutor.shutdownNow();
            heartbeatExecutor = null;
        }
    }

    private void handlePayload(JsonNode node) {
        if (!running) return;
        int op = node.path("op").asInt(-1);
        if (op == 10) {
            long interval = node.path("d").path("heartbeat_interval").asLong(45000);
            log.info("官方机器人收到 HELLO heartbeat_interval={} session={}", interval,
                    sessionId == null || sessionId.isBlank() ? "(none)" : shortId(sessionId));
            startHeartbeat(interval);
            // 有 session_id 先尝试 Resume（官方支持 5 分钟内恢复），失败再 Identify
            if (sessionId != null && !sessionId.isBlank()) {
                resume();
            } else {
                identify();
            }
            return;
        }
        if (op == 11) return;
        if (op == 7) {
            log.info("官方机器人收到 Reconnect");
            online = false;
            WebSocket ws = socket;
            if (ws != null) ws.abort();
            return;
        }
        if (op == 9) {
            log.warn("官方机器人 Invalid Session，清空 session 后重新 Identify");
            online = false;
            accessToken = "";
            sessionId = "";
            lastSeq = 0;
            cancelResumeFallback();
            return;
        }
        if (op != 0) return;

        if (node.has("s")) lastSeq = node.path("s").asInt(lastSeq);
        String type = node.path("t").asText("");
        JsonNode d = node.path("d");
        if ("READY".equals(type)) {
            online = true;
            botId = d.path("user").path("id").asText("");
            String actualName = d.path("user").path("username").asText("");
            String previousName = configuredBotName;
            identity.setActualName(actualName);
            try {
                String persistedPrevious = userBots.previousBotName();
                if (persistedPrevious != null && !persistedPrevious.isBlank()
                        && !persistedPrevious.equals(actualName)) {
                    previousName = persistedPrevious;
                }
            } catch (Exception ignoredByDesign) {
                log.debug("读取历史机器人昵称失败，沿用内存值");
            }
            if (actualName != null && !actualName.isBlank()) {
                configuredBotName = actualName;
            }
            try {
                Long ownerId = userBots.active().map(b -> b.getUserId()).orElse(null);
                userBots.syncActualBotName(ownerId, actualName);
            } catch (Exception e) {
                log.debug("同步机器人昵称失败: {}", e.getMessage());
            }
            // 改名后群名缓存会过期，清掉让下一条消息拿到新群名
            groupNameCache.clear();
            groupNameCacheAt.clear();
            String newSessionId = d.path("session_id").asText("");
            if (!newSessionId.isBlank()) sessionId = newSessionId;
            cancelResumeFallback();
            log.info("官方机器人 READY botId={} name={} previous={} session={}", botId, actualName,
                    previousName, shortId(sessionId));
            refreshKnownGroupNamesAsync(previousName, actualName);
            return;
        }
        if ("RESUMED".equals(type)) {
            online = true;
            cancelResumeFallback();
            log.info("官方机器人 RESUMED session={} seq={}", shortId(sessionId), lastSeq);
            return;
        }
        if ("C2C_MESSAGE_CREATE".equals(type)) {
            try {
                direct.getObject().receive(ownerId, appId, d);
            } catch (RuntimeException e) {
                log.warn("官方私聊入库异常 类型={}", e.getClass().getSimpleName());
            }
        } else if ("GROUP_AT_MESSAGE_CREATE".equals(type)) {
            recordInbound(groupFrom(d), d);
            log.info("官方群事件 t={} group={} contentLen={}", type,
                    shortId(d.path("group_openid").asText("")), d.path("content").asText("").length());
            ingestService.ingest(d, true);
        } else if ("GROUP_MESSAGE_CREATE".equals(type)) {
            recordInbound(groupFrom(d), d);
            boolean mentioned = false;
            for (JsonNode mention : d.path("mentions")) {
                if (mention.path("is_you").asBoolean(false)) { mentioned = true; break; }
            }
            log.info("官方群事件 t={} group={} mentioned={}", type,
                    shortId(d.path("group_openid").asText("")), mentioned);
            ingestService.ingest(d, mentioned);
        }
    }

    private static String groupFrom(JsonNode eventData) {
        return eventData == null ? "" : eventData.path("group_openid").asText("");
    }

    private void recordInbound(String groupOpenid, JsonNode eventData) {
        String messageId = eventData == null ? "" : eventData.path("id").asText("");
        if (!groupOpenid.isBlank() && !messageId.isBlank()) {
            messagingPolicy.recordInbound(groupOpenid, messageId);
        }
    }

    /**
     * 被动回复窗口预检：优先用网关实际收到事件的时间；进程重启后回退到入库消息的接收/发送时间。
     * 返回 null 表示在窗口内，否则返回可展示给用户的拒绝原因。
     */
    public String passiveReplyBlockedReason(String groupOpenid, String replyMessageId) {
        if (replyMessageId == null || replyMessageId.isBlank()) return null;
        if (messagingPolicy.inboundAt(groupOpenid, replyMessageId) == null) {
            Long persistedAt = lookupPersistedReceiptAt(groupOpenid, replyMessageId);
            if (persistedAt != null) {
                messagingPolicy.recordInboundAt(groupOpenid, replyMessageId, persistedAt);
            }
        }
        return messagingPolicy.passiveReplyBlockedReason(groupOpenid, replyMessageId);
    }

    /** 主动消息本地额度只读预检；真正发送时仍会以原子占用结果为准。 */
    public String activeMessageBlockedReason(String groupOpenid) {
        return messagingPolicy.activeMessageBlockedReason(groupOpenid);
    }

    private Long lookupPersistedReceiptAt(String groupOpenid, String messageId) {
        try {
            com.qqai.service.MessageService messageService = messageServiceProvider.getIfAvailable();
            if (messageService == null) return null;
            com.qqai.entity.Message message = messageService
                    .findByGroupIdAndMessageId(groupOpenid, messageId).orElse(null);
            if (message == null) return null;
            Long receiveMs = message.getServerRecvMs();
            if (receiveMs != null && receiveMs > 0) return receiveMs;
            java.time.LocalDateTime sendTime = message.getSendTime();
            return sendTime == null ? null
                    : sendTime.atZone(java.time.ZoneId.of("Asia/Shanghai")).toInstant().toEpochMilli();
        } catch (Exception e) {
            log.debug("读取官方源消息时间失败 group={} id={}: {}",
                    shortId(groupOpenid), shortId(messageId), e.getMessage());
            return null;
        }
    }

    public boolean sendGroupMessage(String groupOpenid, String text) {
        return sendGroupMessage(groupOpenid, text, null, 1);
    }

    /** replyMessageId 非空时按官方“被动回复”发送（msg_id + msg_seq）。 */
    public boolean sendGroupMessage(String groupOpenid, String text, String replyMessageId, int msgSeq) {
        return sendGroupTextWithReceipt(groupOpenid, text, replyMessageId, msgSeq).success();
    }

    /** 回执 id 是本次发出的消息，不能用被回复的 msg_id 替代。 */
    public ImSendResult sendGroupTextWithReceipt(String groupOpenid, String text, String replyMessageId, int msgSeq) {
        ImSendResult failed = new ImSendResult(false, null, "官方机器人发送失败（未连接、频控或消息已过期）");
        if (!online) {
            log.warn("官方机器人未在线，拒绝发送群消息 group={}", groupOpenid);
            return failed;
        }
        if (!admitMessage(groupOpenid, replyMessageId)) return failed;
        try {
            ObjectNode body = mapper.createObjectNode();
            body.put("msg_type", 0);
            body.put("content", text == null ? "" : text);
            if (replyMessageId != null && !replyMessageId.isBlank()) {
                body.put("msg_id", replyMessageId);
                body.put("msg_seq", Math.max(1, msgSeq));
            }
            HttpRequest req = HttpRequest.newBuilder(URI.create(API + "/v2/groups/" + groupOpenid + "/messages"))
                    .timeout(Duration.ofSeconds(20))
                    .header("Authorization", "QQBot " + getAccessToken())
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(body), StandardCharsets.UTF_8))
                    .build();
            HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            JsonNode json = mapper.readTree(resp.body());
            if (json == null || !json.isObject()) return failed;
            int code = json.path("err_code").asInt();
            if (code == 0) code = json.path("code").asInt();
            int status = resp.statusCode();
            if (code == 40034105) return new ImSendResult(false, null, ACTIVE_SEND_DENIED);
            if (status / 100 != 2 || code != 0) {
                log.warn("官方机器人发群消息失败 group={}", shortId(groupOpenid));
                return failed;
            }
            if (json.isEmpty()) return new ImSendResult(false, null, "官方机器人未收到发送确认，请先到 QQ 群核实，避免重复发送");
            String sentId = json.path("id").asText(null);
            return new ImSendResult(true, sentId, null);
        } catch (Exception e) {
            log.warn("官方机器人发群消息异常 group={}: {}", groupOpenid, e.getMessage());
            return failed;
        }
    }

    /** 仅由本机发送回执触发。官方确认 204 后才向网页报告撤回成功。 */
    boolean recallGroupText(String groupOpenid, String sentId) {
        if (!online) return false;
        try {
            URI uri = org.springframework.web.util.UriComponentsBuilder.fromUriString(API)
                    .pathSegment("v2", "groups", groupOpenid, "messages", sentId)
                    .build().encode().toUri();
            HttpRequest req = HttpRequest.newBuilder(uri)
                    .timeout(Duration.ofSeconds(12))
                    .header("Authorization", "QQBot " + getAccessToken())
                    .DELETE().build();
            HttpResponse<Void> response = http.send(req, HttpResponse.BodyHandlers.discarding());
            if (response.statusCode() == 204) return true;
            log.warn("官方群文字撤回未确认 group={} status={}", shortId(groupOpenid), response.statusCode());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            log.warn("官方群文字撤回请求异常 group={} type={}", shortId(groupOpenid), e.getClass().getSimpleName());
        }
        return false;
    }

    /** 上传群富媒体（语音/文件），返回 file_info；file_data 采用 Base64，限制 5MB。 */
    public String uploadGroupMedia(String groupOpenid, int fileType, String fileName, byte[] data) {
        if (!online || data == null || data.length == 0) return "";
        if (data.length > 5 * 1024 * 1024) {
            log.warn("官方群媒体超过 5MB，请改用分片上传 size={}", data.length);
            return "";
        }
        try {
            ObjectNode body = mapper.createObjectNode();
            body.put("file_type", fileType);
            body.put("file_name", fileName == null ? "file.bin" : fileName);
            body.put("file_data", java.util.Base64.getEncoder().encodeToString(data));
            body.put("srv_send_msg", false);
            HttpRequest req = HttpRequest.newBuilder(URI.create(API + "/v2/groups/" + groupOpenid + "/files"))
                    .timeout(Duration.ofSeconds(60))
                    .header("Authorization", "QQBot " + getAccessToken())
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(body), StandardCharsets.UTF_8))
                    .build();
            HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            JsonNode json = mapper.readTree(resp.body());
            String info = json.path("file_info").asText("");
            if (info.isBlank()) {
                log.warn("官方群媒体上传失败 status={} body={}", resp.statusCode(), resp.body().substring(0, Math.min(300, resp.body().length())));
            }
            return info;
        } catch (Exception e) {
            log.warn("官方群媒体上传异常: {}", e.getMessage());
            return "";
        }
    }

    private static final String ACTIVE_SEND_DENIED = "官方机器人主动发言被 QQ 拒绝（40034105）。请先回复群成员的新消息，或由群主开启「机器人主动在群聊内发言」";

    /** 发送富媒体；fileInfo 来自 uploadGroupMedia。 */
    public boolean sendGroupMedia(String groupOpenid, String fileInfo, String replyMessageId, int msgSeq) {
        if (!online || fileInfo == null || fileInfo.isBlank()) return false;
        if (!admitMessage(groupOpenid, replyMessageId)) return false;
        try {
            ObjectNode body = mapper.createObjectNode();
            body.put("msg_type", 7);
            body.put("content", "");
            ObjectNode media = body.putObject("media");
            media.put("file_info", fileInfo);
            if (replyMessageId != null && !replyMessageId.isBlank()) {
                body.put("msg_id", replyMessageId);
                body.put("msg_seq", Math.max(1, msgSeq));
            }
            HttpRequest req = HttpRequest.newBuilder(URI.create(API + "/v2/groups/" + groupOpenid + "/messages"))
                    .timeout(Duration.ofSeconds(30))
                    .header("Authorization", "QQBot " + getAccessToken())
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(body), StandardCharsets.UTF_8))
                    .build();
            HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            JsonNode json = mapper.readTree(resp.body());
            if (json == null || !json.isObject()) return false;
            int code = json.path("err_code").asInt();
            if (code == 0) code = json.path("code").asInt();
            int status = resp.statusCode();
            if (status / 100 != 2 || code != 0) {
                log.warn("官方群媒体发送失败 HTTP={} code={}", status, code);
                if (code == 40034105) {
                    throw new BizException(403, ACTIVE_SEND_DENIED);
                }
                return false;
            }
            if (json.path("id").asText("").isBlank()) {
                throw new BizException(502, "官方机器人未收到附件发送回执，请先到 QQ 群核实，避免重复发送");
            }
            return true;
        } catch (BizException e) {
            throw e;
        } catch (Exception e) {
            log.warn("官方群媒体发送异常: {}", e.getMessage());
            return false;
        }
    }

    /**
     * 所有官方文本/富媒体发送的统一准入：带 msg_id 校验被动窗口；
     * 不带 msg_id 占用一次主动消息本地额度（Bot/单群每分钟 + 单群每日）。
     */
    private boolean admitMessage(String groupOpenid, String replyMessageId) {
        if (replyMessageId != null && !replyMessageId.isBlank()) {
            String reason = passiveReplyBlockedReason(groupOpenid, replyMessageId);
            if (reason != null) {
                log.warn("官方被动回复被本地窗口拦截 group={} source={}: {}",
                        shortId(groupOpenid), shortId(replyMessageId), reason);
                return false;
            }
            return true;
        }
        OfficialMessagingPolicy.ActiveDecision decision = messagingPolicy.tryAcquireActive(groupOpenid);
        if (!decision.allowed()) {
            log.warn("官方主动消息被本地频控拦截 group={}: {}", shortId(groupOpenid), decision.reason());
            return false;
        }
        return true;
    }

    /**
     * READY 后异步刷新已知官方群的群名（改名/群改名的场景）。
     * 失败只记日志，不阻塞网关。
     */
    private void refreshKnownGroupNamesAsync(String previousBotName, String currentBotName) {
        try {
            Long owner = userBots.active().map(b -> b.getUserId()).orElse(null);
            if (owner == null) return;
            java.util.List<String> groupIds = bindingService.groupIds(owner);
            if (groupIds == null || groupIds.isEmpty()) return;
            String ownerQq = channelService.officialAppId();
            CompletableFuture.runAsync(() -> {
                for (String gid : groupIds) {
                    try {
                        String name = groupName(gid);
                        if (name == null || name.isBlank()) continue;
                        // 官方接口的群名可能还带着旧机器人名（平台改名后群名不会自动跟着改），
                        // 这里按“旧名 -> 新名”做一次替换，避免网页一直显示旧名字。
                        if (previousBotName != null && !previousBotName.isBlank()
                                && currentBotName != null && !currentBotName.isBlank()
                                && !previousBotName.equals(currentBotName)
                                && name.contains(previousBotName)) {
                            name = name.replace(previousBotName, currentBotName);
                        }
                        groupServiceProvider.getObject().saveOfficialGroupInfo(ownerQq, gid, name);
                        log.info("官方群名已刷新 group={} name={}", shortId(gid), name);
                    } catch (Exception e) {
                        log.debug("刷新官方群名失败 group={}: {}", shortId(gid), e.getMessage());
                    }
                }
            });
        } catch (Exception e) {
            log.debug("刷新官方群名任务启动失败: {}", e.getMessage());
        }
    }

    public String groupName(String groupOpenid) {
        String cached = groupNameCache.get(groupOpenid);
        Long at = groupNameCacheAt.get(groupOpenid);
        if (cached != null && at != null && System.currentTimeMillis() - at < 10 * 60_000L) return cached;
        try {
            HttpRequest req = HttpRequest.newBuilder(URI.create(API + "/v2/groups/" + groupOpenid + "/info"))
                    .timeout(Duration.ofSeconds(10))
                    .header("Authorization", "QQBot " + getAccessToken())
                    .GET().build();
            HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            JsonNode json = mapper.readTree(resp.body());
            String name = json.path("group_name").asText("");
            if (!name.isBlank()) {
                groupNameCache.put(groupOpenid, name);
                groupNameCacheAt.put(groupOpenid, System.currentTimeMillis());
            }
            return name;
        } catch (Exception e) {
            return "";
        }
    }

    public JsonNode listMembers(String groupOpenid, int limit) {
        try {
            String url = API + "/v2/groups/" + groupOpenid + "/members?limit=" + Math.min(Math.max(limit, 1), 30);
            HttpRequest req = HttpRequest.newBuilder(URI.create(url))
                    .timeout(Duration.ofSeconds(10))
                    .header("Authorization", "QQBot " + getAccessToken())
                    .GET().build();
            HttpResponse<String> resp = http.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            return mapper.readTree(resp.body());
        } catch (Exception e) {
            log.debug("官方机器人成员列表失败 group={}: {}", groupOpenid, e.getMessage());
            return null;
        }
    }

    private static String shortId(String id) {
        if (id == null) return "";
        return id.length() <= 8 ? id : id.substring(0, 8);
    }

    private final class Listener implements WebSocket.Listener {
        private final CountDownLatch closed;
        private final StringBuilder buffer = new StringBuilder();

        private Listener(CountDownLatch closed) { this.closed = closed; }

        @Override
        public void onOpen(WebSocket webSocket) {
            log.info("官方机器人 WebSocket onOpen");
            OfficialBotGateway.this.socket = webSocket;
            webSocket.request(1);
        }

        @Override
        public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
            buffer.append(data);
            if (last) {
                String text = buffer.toString();
                buffer.setLength(0);
                try {
                    log.debug("官方机器人 WS 收到: {}", text.length() > 300 ? text.substring(0, 300) : text);
                    handlePayload(mapper.readTree(text));
                } catch (Exception e) {
                    log.warn("官方机器人事件解析失败: {}", e.getMessage());
                }
            }
            webSocket.request(1);
            return null;
        }

        @Override
        public CompletionStage<?> onClose(WebSocket webSocket, int statusCode, String reason) {
            online = false;
            log.info("官方机器人 WebSocket 关闭 code={} reason={}", statusCode, reason);
            closed.countDown();
            return null;
        }

        @Override
        public void onError(WebSocket webSocket, Throwable error) {
            online = false;
            log.warn("官方机器人 WebSocket 错误: {}", error.getMessage());
            closed.countDown();
        }
    }
}
