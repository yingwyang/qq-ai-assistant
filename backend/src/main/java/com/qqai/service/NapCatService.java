package com.qqai.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import jakarta.annotation.PostConstruct;
import org.apache.hc.client5.http.classic.methods.HttpGet;
import org.apache.hc.client5.http.classic.methods.HttpPost;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.CloseableHttpResponse;
import org.apache.hc.core5.http.io.entity.StringEntity;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.File;
import java.io.IOException;
import java.util.List;
import java.util.ArrayList;

import com.qqai.common.ProcessManager;

@Service
public class NapCatService {

    private static final Logger log = LoggerFactory.getLogger(NapCatService.class);

    @Value("${im.onebot.api-url:${napcat.api-url}}")
    private String napcatApiUrl;

    @Value("${im.onebot.api-url:${napcat.onebot-api-url:${napcat.api-url}}}")
    private String onebotApiUrl;

    @Value("${im.onebot.token:${napcat.token}}")
    private String napcatToken;

    @Value("${im.onebot.webui-url:${napcat.webui-url:http://127.0.0.1:6099}}")
    private String napcatWebuiUrl;

    @Value("${im.onebot.webhook-token:${napcat.webhook-token:}}")
    private String napcatWebhookToken;

    @Value("${server.port:8081}")
    private int serverPort;

    @Autowired
    private ConfigService configService;

    /** 业务指标（Spring 容器里一定有；单测手工 new 时为 null，埋点自动跳过） */
    @Autowired(required = false)
    private com.qqai.metrics.MetricsRecorder metrics;

    @PostConstruct
    void applyImChannelOverrides() {
        // Spring @Value 不读 data/application-override.properties；后台切换 SnowLuma 后
        // 需要在这里把持久化覆盖项灌进运行时字段，否则重启仍打旧 NapCat 端口。
        String api = configService.getEffectiveValue("im.onebot.api-url");
        if (!api.isBlank()) {
            napcatApiUrl = api;
            onebotApiUrl = api;
        }
        String token = configService.getEffectiveValue("im.onebot.token");
        if (!token.isBlank()) napcatToken = token;
        String webui = configService.getEffectiveValue("im.onebot.webui-url");
        if (!webui.isBlank()) napcatWebuiUrl = webui;
    }

    @Autowired
    private CloseableHttpClient httpClient;

    @Autowired
    private MediaDownloadService mediaDownloadService;

    @Autowired
    private ProcessManager processManager;

    private final ObjectMapper objectMapper = new ObjectMapper();

    private String credential;

    private String getCredential() throws Exception {
        // 简化认证流程，直接返回token作为credential
        return napcatToken;
    }
    
    private void setAuthHeader(HttpGet httpGet) {
        // NapCat 使用 Authorization: Bearer token 格式
        httpGet.setHeader("Authorization", "Bearer " + napcatToken);
        // 也尝试其他可能的认证格式
        httpGet.setHeader("token", napcatToken);
        httpGet.setHeader("x-token", napcatToken);
    }

    private String generateSHA256(String input) throws NoSuchAlgorithmException {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        byte[] hash = digest.digest(input.getBytes());
        StringBuilder hexString = new StringBuilder();
        for (byte b : hash) {
            String hex = Integer.toHexString(0xff & b);
            if (hex.length() == 1) hexString.append('0');
            hexString.append(hex);
        }
        return hexString.toString();
    }

    public String getLoginQrCode() throws Exception {
        CloseableHttpClient httpClient = this.httpClient;
        
        // 尝试多个可能的 API 端点
        String[] possibleEndpoints = {
            "/api/QQLogin/GetQQLoginQrcode",
            "/QQLogin/GetQQLoginQrcode",
            "/api/Auth/GetLoginQrCode",
            "/auth/qrcode"
        };
        
        for (String endpoint : possibleEndpoints) {
            try {
                HttpGet httpGet = new HttpGet(napcatApiUrl + endpoint);
                httpGet.setHeader("Content-Type", "application/json");
                setAuthHeader(httpGet);

                try (CloseableHttpResponse response = httpClient.execute(httpGet)) {
                    BufferedReader reader = new BufferedReader(
                        new InputStreamReader(response.getEntity().getContent())
                    );
                    StringBuilder responseContent = new StringBuilder();
                    String line;
                    while ((line = reader.readLine()) != null) {
                        responseContent.append(line);
                    }

                    String responseStr = responseContent.toString();
                    log.debug("QR code response from {}: {}", endpoint, responseStr);
                    
                    // 如果返回的是 JSON，尝试解析
                    if (responseStr.startsWith("{")) {
                        JsonNode responseJson = objectMapper.readTree(responseStr);
                        // 尝试不同的字段名
                        if (responseJson.has("qrcodeurl")) {
                            return responseJson.get("qrcodeurl").asText();
                        } else if (responseJson.has("qrCode")) {
                            return responseJson.get("qrCode").asText();
                        } else if (responseJson.has("url")) {
                            return responseJson.get("url").asText();
                        }
                    }
                }
            } catch (Exception e) {
                log.debug("QR endpoint {} failed: {}", endpoint, e.getMessage());
            }
        }
        
        // 如果 API 调用都失败，返回本地二维码图片路径
        return "local:" + getQrCodePath();
    }

    /**
     * 权威登录判定：OneBot /get_login_info（QQ 在线才有 user_id）。
     * 旧实现依赖配置文件/二维码时间/未公开 WebUI 端点，已登录时可能误报 false；
     * 旧逻辑保留为 fallback，仅在 OneBot 接口不可用时启用。
     */
    public boolean checkLoginStatus() {
        if (getLoginInfo() != null) {
            return true;
        }
        try {
            return checkLoginStatusFallback();
        } catch (Exception e) {
            log.debug("NapCat 登录态回退判定失败: {}", e.getMessage());
            return false;
        }
    }

    /**
     * 运行时应用 OneBot 覆盖配置（SnowLuma / NapCat 共用）。
     * 后台保存 SnowLuma 的 HTTP 地址/Token 后立刻生效，不必等重启。
     */
    public void applyOneBotConfig(String apiUrl, String token, String webuiUrl) {
        if (apiUrl != null && !apiUrl.isBlank()) {
            napcatApiUrl = apiUrl.trim();
            onebotApiUrl = apiUrl.trim();
        }
        if (token != null && !token.isBlank()) {
            napcatToken = token.trim();
        }
        if (webuiUrl != null && !webuiUrl.isBlank()) {
            napcatWebuiUrl = webuiUrl.trim();
        }
        log.info("OneBot 运行时配置已更新 apiUrl={} tokenConfigured={}", onebotApiUrl, !napcatToken.isBlank());
    }

    /**
     * 探测 OneBot HTTP 是否可达、是否已登录（SnowLuma/NapCat 通用）。
     * 3 秒超时，避免后台“测试配置”按钮被不可达地址拖住。
     */
    public java.util.Map<String, Object> probeOneBot() {
        java.util.Map<String, Object> out = new java.util.LinkedHashMap<>();
        String base = onebotApiUrl != null && !onebotApiUrl.isBlank() ? onebotApiUrl : napcatApiUrl;
        out.put("apiUrl", base);
        long start = System.currentTimeMillis();
        try {
            com.fasterxml.jackson.databind.JsonNode resp = java.util.concurrent.CompletableFuture
                    .supplyAsync(() -> {
                        try {
                            return postOneBotEmpty("/get_login_info");
                        } catch (Exception e) {
                            throw new java.util.concurrent.CompletionException(e);
                        }
                    })
                    .get(3, java.util.concurrent.TimeUnit.SECONDS);
            out.put("reachable", resp != null);
            boolean loggedIn = resp != null && "ok".equals(resp.path("status").asText())
                    && resp.path("data").path("user_id").asLong(0) > 0;
            out.put("loggedIn", loggedIn);
            if (loggedIn) {
                out.put("selfId", resp.path("data").path("user_id").asText(""));
                out.put("nickname", resp.path("data").path("nickname").asText(""));
            }
        } catch (java.util.concurrent.TimeoutException e) {
            out.put("reachable", false);
            out.put("error", "Timeout");
        } catch (Exception e) {
            out.put("reachable", false);
            Throwable cause = e.getCause() != null ? e.getCause() : e;
            out.put("error", cause.getClass().getSimpleName());
        }
        out.put("latencyMs", System.currentTimeMillis() - start);
        return out;
    }

    /** 当前登录 QQ 的 OneBot data 节点；未登录/不可用返回 null。 */
    public com.fasterxml.jackson.databind.JsonNode getLoginInfo() {
        try {
            com.fasterxml.jackson.databind.JsonNode resp = postOneBotEmpty("/get_login_info");
            if (resp != null && "ok".equals(resp.path("status").asText())
                    && resp.path("data").path("user_id").asLong(0) > 0) {
                return resp.get("data");
            }
        } catch (Exception e) {
            log.debug("查询 NapCat 登录信息失败: {}", e.getMessage());
        }
        return null;
    }

    /** 向 OneBot HTTP API 发空对象 POST（带 Bearer token），返回解析后的 JSON。 */
    private com.fasterxml.jackson.databind.JsonNode postOneBotEmpty(String path) throws Exception {
        String baseUrl = onebotApiUrl != null && !onebotApiUrl.isBlank() ? onebotApiUrl : napcatApiUrl;
        HttpPost post = new HttpPost(baseUrl + path);
        post.setHeader("Content-Type", "application/json");
        post.setHeader("Authorization", "Bearer " + napcatToken);
        post.setEntity(new StringEntity("{}", java.nio.charset.StandardCharsets.UTF_8));
        try (CloseableHttpResponse response = httpClient.execute(post)) {
            String body = new String(response.getEntity().getContent().readAllBytes(),
                    java.nio.charset.StandardCharsets.UTF_8);
            if (body.isBlank()) return null;
            return objectMapper.readTree(body);
        }
    }

    private boolean checkLoginStatusFallback() throws Exception {
        log.info("Checking NapCat login status...");
        
        // 方法1: 首先检查 NapCat API 是否可访问（优先检查实际登录状态）
        log.info("Method 1: Checking NapCat API accessibility...");
        if (isNapCatApiAccessible()) {
            // API 可访问，再检查配置文件
            try {
                String configPath = getNapCatConfigPath();
                File configDir = new File(configPath);
                
                if (configDir.exists() && configDir.isDirectory()) {
                    File[] configFiles = configDir.listFiles((dir, name) -> {
                        return name.startsWith("napcat_") 
                            && !name.startsWith("napcat_protocol_") 
                            && !name.startsWith("onebot11_")
                            && name.endsWith(".json");
                    });
                    
                    if (configFiles != null && configFiles.length > 0) {
                        for (File configFile : configFiles) {
                            String fileName = configFile.getName();
                            String qqNumber = fileName.replace("napcat_", "").replace(".json", "");
                            if (qqNumber.matches("\\d+")) {
                                log.info("✅ NapCat is logged in with QQ: {}", qqNumber);
                                return true;
                            }
                        }
                    }
                }
            } catch (Exception e) {
                log.debug("Config check failed: {}", e.getMessage());
            }
        }
        
        // 方法2: 检查是否有未过期的二维码（如果有最近生成的二维码，说明正在等待登录）
        log.info("Method 2: Checking QR code status...");
        try {
            String qrCodePath = getNapCatQrCodePath();
            File qrCodeFile = new File(qrCodePath);
            if (qrCodeFile.exists()) {
                long lastModified = qrCodeFile.lastModified();
                long now = System.currentTimeMillis();
                long fiveMinutes = 5 * 60 * 1000;
                if (now - lastModified < fiveMinutes) {
                    log.info("Method 2: QR code is recent, NapCat is waiting for login");
                    return false;
                }
            }
        } catch (Exception e) {
            log.debug("QR code check failed: {}", e.getMessage());
        }
        
        // 方法3: 尝试调用 NapCat API 检查登录状态（备用方案）
        log.info("Method 3: Trying API endpoints...");
        CloseableHttpClient httpClient = this.httpClient;
        
        // NapCat 使用 URL 参数传递 token: ?token=xxx
        String authParam = "?token=" + napcatToken;
        
        // 尝试多个可能的 API 端点
        String[] possibleEndpoints = {
            "/api/QQLogin/CheckLoginStatus",
            "/QQLogin/CheckLoginStatus", 
            "/api/Auth/CheckLoginStatus",
            "/auth/check"
        };
        
        for (String endpoint : possibleEndpoints) {
            try {
                // 在 URL 中添加 token 参数
                HttpGet httpGet = new HttpGet(napcatApiUrl + endpoint + authParam);
                httpGet.setHeader("Content-Type", "application/json");

                try (CloseableHttpResponse response = httpClient.execute(httpGet)) {
                    BufferedReader reader = new BufferedReader(
                        new InputStreamReader(response.getEntity().getContent())
                    );
                    StringBuilder responseContent = new StringBuilder();
                    String line;
                    while ((line = reader.readLine()) != null) {
                        responseContent.append(line);
                    }

                    String responseStr = responseContent.toString();
                    log.debug("Login status response from {}: {}", endpoint, responseStr);
                    
                    // 如果返回的是 JSON，尝试解析
                    if (responseStr.startsWith("{")) {
                        JsonNode responseJson = objectMapper.readTree(responseStr);

                        // 检查是否有错误
                        if (responseJson.has("code") && responseJson.get("code").asInt() == -1) {
                            log.debug("Auth failed for endpoint: {}", endpoint);
                            continue;
                        }

                        // 尝试不同的字段名
                        if (responseJson.has("isLogin")) {
                            boolean isLogin = responseJson.get("isLogin").asBoolean();
                            log.info("✅ Method 2 SUCCESS: isLogin = {}", isLogin);
                            return isLogin;
                        } else if (responseJson.has("loggedIn")) {
                            boolean loggedIn = responseJson.get("loggedIn").asBoolean();
                            log.info("✅ Method 2 SUCCESS: loggedIn = {}", loggedIn);
                            return loggedIn;
                        } else if (responseJson.has("login")) {
                            boolean login = responseJson.get("login").asBoolean();
                            log.info("✅ Method 2 SUCCESS: login = {}", login);
                            return login;
                        } else if (responseJson.has("data")) {
                            // 有些 API 返回 data 字段
                            JsonNode data = responseJson.get("data");
                            if (data != null && data.isObject()) {
                                if (data.has("isLogin")) {
                                    boolean isLogin = data.get("isLogin").asBoolean();
                                    log.info("✅ Method 2 SUCCESS: data.isLogin = {}", isLogin);
                                    return isLogin;
                                }
                            }
                        }
                    }
                }
            } catch (Exception e) {
                log.debug("Endpoint {} failed: {}", endpoint, e.getMessage());
            }
        }
        
        log.warn("❌ All methods failed, returning false");
        return false;
    }
    
    private String getNapCatQrCodePath() throws Exception {
        String projectRoot = System.getProperty("user.dir");
        String qrCodePath = projectRoot + File.separator + ".." + File.separator + ".." + File.separator + "napcat" + File.separator + "NapCat.Shell" + File.separator + "cache" + File.separator + "qrcode.png";
        return new File(qrCodePath).getCanonicalFile().getAbsolutePath();
    }
    
    private boolean isNapCatApiAccessible() {
        try {
            CloseableHttpClient httpClient = this.httpClient;
            // 尝试访问 NapCat 的 WebUI 端点，使用 URL 参数传递 token
            HttpGet httpGet = new HttpGet(napcatApiUrl + "/api/QQLogin/CheckLoginStatus?token=" + napcatToken);
            
            try (CloseableHttpResponse response = httpClient.execute(httpGet)) {
                int statusCode = response.getCode();
                log.debug("NapCat API check status: {}", statusCode);
                return statusCode == 200;
            }
        } catch (Exception e) {
            log.debug("NapCat API accessibility check failed: {}", e.getMessage());
            return false;
        }
    }
    
    private String getNapCatConfigPath() throws Exception {
        String projectRoot = System.getProperty("user.dir");
        String configPath = projectRoot + File.separator + ".." + File.separator + ".." + File.separator + "napcat" + File.separator + "NapCat.Shell" + File.separator + "config";
        return new File(configPath).getCanonicalFile().getAbsolutePath();
    }

    private String getLastQqNumber() {
        try {
            String configPath = getNapCatConfigPath();
            File configDir = new File(configPath);
            if (!configDir.exists() || !configDir.isDirectory()) {
                return null;
            }
            File[] files = configDir.listFiles((dir, name) -> name.startsWith("napcat_") && name.endsWith(".json") && !name.startsWith("napcat_protocol_"));
            if (files == null || files.length == 0) {
                return null;
            }
            // 按修改时间排序，取最新的
            File latestFile = files[0];
            for (File file : files) {
                if (file.lastModified() > latestFile.lastModified()) {
                    latestFile = file;
                }
            }
            String fileName = latestFile.getName();
            // napcat_2488130337.json -> 2488130337
            String qq = fileName.replace("napcat_", "").replace(".json", "");
            return qq.matches("\\d+") ? qq : null;
        } catch (Exception e) {
            log.error("获取最近QQ号失败: {}", e.getMessage());
            return null;
        }
    }

    @Autowired
    private com.qqai.component.ComponentOrchestrator componentOrchestrator;



    public void subscribeToMessages() throws Exception {
        // 实现订阅消息的逻辑
        // 这里可以设置webhook或轮询机制来接收QQ消息
    }

    public String getQrCodePath() throws Exception {
        String projectRoot = System.getProperty("user.dir");
        String qrCodePath = projectRoot + File.separator + ".." + File.separator + ".." + File.separator + "napcat" + File.separator + "NapCat.Shell" + File.separator + "cache" + File.separator + "qrcode.png";
        return new File(qrCodePath).getCanonicalFile().getAbsolutePath();
    }

    public List<String> getConfiguredQqNumbers() throws Exception {
        List<String> qqNumbers = new ArrayList<>();
        String configPath = getNapCatConfigPath();
        File configDir = new File(configPath);
        if (!configDir.exists() || !configDir.isDirectory()) {
            return qqNumbers;
        }
        File[] files = configDir.listFiles((dir, name) ->
                name.startsWith("napcat_") && name.endsWith(".json")
                        && !name.startsWith("napcat_protocol_")
                        && !name.startsWith("napcat.json"));
        if (files == null || files.length == 0) {
            return qqNumbers;
        }
        for (File file : files) {
            String qq = file.getName().replace("napcat_", "").replace(".json", "");
            if (qq.matches("\\d+")) {
                qqNumbers.add(qq);
            }
        }
        return qqNumbers;
    }

    public boolean isOneBotConfigured(String qqNumber) throws Exception {
        String configPath = getNapCatConfigPath();
        File onebotConfig = new File(configPath, "onebot11_" + qqNumber + ".json");
        return onebotConfig.exists();
    }

    public boolean autoConfigureOneBot(String qqNumber) throws Exception {
        String configPath = getNapCatConfigPath();
        File onebotConfig = new File(configPath, "onebot11_" + qqNumber + ".json");
        
        String webhookUrl = "http://localhost:" + serverPort + "/?access_token=" + napcatWebhookToken;
        String token = napcatToken != null && !napcatToken.isBlank() ? napcatToken : "";

        ObjectNode root;
        
        if (onebotConfig.exists()) {
            log.info("QQ {} 的 onebot11 配置已存在，检查是否需要更新", qqNumber);
            root = (ObjectNode) objectMapper.readTree(onebotConfig);
        } else {
            root = objectMapper.createObjectNode();
        }

        ObjectNode network;
        if (root.has("network")) {
            network = (ObjectNode) root.get("network");
        } else {
            network = objectMapper.createObjectNode();
            root.set("network", network);
        }
        
        if (!network.has("httpServers") || network.get("httpServers").isNull() || !network.get("httpServers").isArray()) {
            ArrayNode httpServers = objectMapper.createArrayNode();
            ObjectNode httpServer = objectMapper.createObjectNode();
            httpServer.put("enable", true);
            httpServer.put("name", "OneBotHTTP");
            httpServer.put("host", "0.0.0.0");
            httpServer.put("port", 6100);
            httpServer.put("enableCors", true);
            httpServer.put("enableWebsocket", true);
            httpServer.put("messagePostFormat", "array");
            httpServer.put("token", token);
            httpServer.put("debug", false);
            httpServers.add(httpServer);
            network.set("httpServers", httpServers);
        }

        if (!network.has("httpSseServers") || network.get("httpSseServers").isNull() || !network.get("httpSseServers").isArray()) {
            network.set("httpSseServers", objectMapper.createArrayNode());
        }

        ArrayNode httpClients;
        if (network.has("httpClients") && network.get("httpClients").isArray()) {
            httpClients = (ArrayNode) network.get("httpClients");
        } else {
            httpClients = objectMapper.createArrayNode();
            network.set("httpClients", httpClients);
        }

        boolean hasBackendClient = false;
        for (int i = 0; i < httpClients.size(); i++) {
            ObjectNode client = (ObjectNode) httpClients.get(i);
            if ("铃音QQ对话后端".equals(client.get("name").asText())) {
                hasBackendClient = true;
                client.put("enable", true);
                client.put("url", webhookUrl);
                client.put("reportSelfMessage", true);
                client.put("messagePostFormat", "array");
                client.put("token", napcatWebhookToken != null ? napcatWebhookToken : "");
                client.put("debug", false);
                break;
            }
        }

        if (!hasBackendClient) {
            ObjectNode httpClient = objectMapper.createObjectNode();
            httpClient.put("enable", true);
            httpClient.put("name", "铃音QQ对话后端");
            httpClient.put("url", webhookUrl);
            httpClient.put("reportSelfMessage", true);
            httpClient.put("messagePostFormat", "array");
            httpClient.put("token", napcatWebhookToken != null ? napcatWebhookToken : "");
            httpClient.put("debug", false);
            httpClients.add(httpClient);
        }

        if (!network.has("websocketServers") || network.get("websocketServers").isNull() || !network.get("websocketServers").isArray()) {
            network.set("websocketServers", objectMapper.createArrayNode());
        }
        if (!network.has("websocketClients") || network.get("websocketClients").isNull() || !network.get("websocketClients").isArray()) {
            network.set("websocketClients", objectMapper.createArrayNode());
        }
        if (!network.has("plugins") || network.get("plugins").isNull() || !network.get("plugins").isArray()) {
            network.set("plugins", objectMapper.createArrayNode());
        }

        if (!root.has("musicSignUrl")) {
            root.put("musicSignUrl", "");
        }
        if (!root.has("enableLocalFile2Url")) {
            root.put("enableLocalFile2Url", false);
        }
        if (!root.has("parseMultMsg")) {
            root.put("parseMultMsg", true);
        }
        if (!root.has("imageDownloadProxy")) {
            root.put("imageDownloadProxy", "");
        }

        if (!root.has("timeout")) {
            ObjectNode timeout = objectMapper.createObjectNode();
            timeout.put("baseTimeout", 10000);
            timeout.put("uploadSpeedKBps", 256);
            timeout.put("downloadSpeedKBps", 256);
            timeout.put("maxTimeout", 1800000);
            root.set("timeout", timeout);
        }

        File parentDir = onebotConfig.getParentFile();
        if (!parentDir.exists()) {
            parentDir.mkdirs();
        }

        objectMapper.writerWithDefaultPrettyPrinter().writeValue(onebotConfig, root);
        log.info("已为 QQ {} 配置/更新 onebot11，webhook: {}", qqNumber, webhookUrl);
        return true;
    }

    public void checkAndAutoConfigureNewQq() throws Exception {
        List<String> configuredQqs = getConfiguredQqNumbers();
        log.info("检测到已配置的 QQ 数量: {}", configuredQqs.size());
        for (String qq : configuredQqs) {
            if (!isOneBotConfigured(qq)) {
                log.info("发现新登录的 QQ: {}，正在自动配置 onebot11...", qq);
                autoConfigureOneBot(qq);
            }
        }
    }

    /**
     * 获取 NapCat WebUI 的访问 URL。
     * token 从后端配置读取，避免硬编码在前端。
     */
    public String getWebUiUrl() {
        String baseUrl = napcatWebuiUrl != null ? napcatWebuiUrl.trim() : "http://127.0.0.1:6099";
        if (baseUrl.endsWith("/")) {
            baseUrl = baseUrl.substring(0, baseUrl.length() - 1);
        }
        String token = napcatToken != null ? napcatToken.trim() : "";
        if (!token.isEmpty()) {
            return baseUrl + "/webui?token=" + token;
        }
        return baseUrl + "/webui";
    }

    /**
     * 获取群成员列表
     */
    public ArrayNode getGroupMemberList(String groupId) {
        return getGroupMemberList(groupId, false);
    }

    /**
     * 获取群成员列表（支持强制刷新缓存）
     */
    public ArrayNode getGroupMemberList(String groupId, boolean noCache) {
        if (groupId == null || groupId.isBlank()) {
            return objectMapper.createArrayNode();
        }
        String baseUrl = onebotApiUrl != null && !onebotApiUrl.isBlank() ? onebotApiUrl : napcatApiUrl;
        CloseableHttpClient httpClient = this.httpClient;
        HttpPost httpPost = new HttpPost(baseUrl + "/get_group_member_list");
        httpPost.setHeader("Content-Type", "application/json");
        httpPost.setHeader("Authorization", "Bearer " + napcatToken);

        ObjectNode body = objectMapper.createObjectNode();
        try {
            body.put("group_id", Long.parseLong(groupId));
        } catch (NumberFormatException e) {
            body.put("group_id", groupId);
        }
        body.put("no_cache", noCache);
        httpPost.setEntity(new StringEntity(body.toString()));

        try (CloseableHttpResponse response = httpClient.execute(httpPost)) {
            BufferedReader reader = new BufferedReader(
                new InputStreamReader(response.getEntity().getContent())
            );
            StringBuilder responseContent = new StringBuilder();
            String line;
            while ((line = reader.readLine()) != null) {
                responseContent.append(line);
            }
            String responseStr = responseContent.toString();
            log.debug("获取群{}成员列表响应: {}", groupId, responseStr.length() > 500 ? responseStr.substring(0, 500) + "..." : responseStr);

            JsonNode json = objectMapper.readTree(responseStr);
            if ("ok".equals(json.get("status").asText()) && json.has("data")) {
                ArrayNode data = (ArrayNode) json.get("data");
                log.info("获取群{}成员列表成功，共 {} 人", groupId, data.size());
                return data;
            } else {
                log.warn("获取群成员列表返回非预期状态: status={}, retcode={}", json.has("status") ? json.get("status").asText() : "null", json.has("retcode") ? json.get("retcode").asInt() : "null");
            }
        } catch (Exception e) {
            log.error("获取群成员列表失败 (groupId={}): {}", groupId, e.getMessage(), e);
        }
        return objectMapper.createArrayNode();
    }

    /**
     * 获取单个群成员信息（用于列表查询失败或缺少特定成员时的兜底）
     */
    public ObjectNode getGroupMemberInfo(String groupId, String userId) {
        if (groupId == null || groupId.isBlank() || userId == null || userId.isBlank()) {
            return null;
        }
        String baseUrl = onebotApiUrl != null && !onebotApiUrl.isBlank() ? onebotApiUrl : napcatApiUrl;
        CloseableHttpClient httpClient = this.httpClient;
        HttpPost httpPost = new HttpPost(baseUrl + "/get_group_member_info");
        httpPost.setHeader("Content-Type", "application/json");
        httpPost.setHeader("Authorization", "Bearer " + napcatToken);

        ObjectNode body = objectMapper.createObjectNode();
        try {
            body.put("group_id", Long.parseLong(groupId));
        } catch (NumberFormatException e) {
            body.put("group_id", groupId);
        }
        try {
            body.put("user_id", Long.parseLong(userId));
        } catch (NumberFormatException e) {
            body.put("user_id", userId);
        }
        body.put("no_cache", false);
        httpPost.setEntity(new StringEntity(body.toString()));

        try (CloseableHttpResponse response = httpClient.execute(httpPost)) {
            BufferedReader reader = new BufferedReader(
                new InputStreamReader(response.getEntity().getContent())
            );
            StringBuilder responseContent = new StringBuilder();
            String line;
            while ((line = reader.readLine()) != null) {
                responseContent.append(line);
            }
            String responseStr = responseContent.toString();
            log.debug("获取群{}成员{}信息响应: {}", groupId, userId, responseStr.length() > 300 ? responseStr.substring(0, 300) + "..." : responseStr);

            JsonNode json = objectMapper.readTree(responseStr);
            if ("ok".equals(json.get("status").asText()) && json.has("data")) {
                return (ObjectNode) json.get("data");
            }
        } catch (Exception e) {
            log.error("获取群成员信息失败 (groupId={}, userId={}): {}", groupId, userId, e.getMessage());
        }
        return null;
    }

    /**
     * 获取QQ陌生人信息（昵称）- 用于QQ绑定时自动填充昵称
     * @param qqNumber QQ号
     * @return 昵称，获取失败返回 null
     */
    public String getStrangerNickname(String qqNumber) {
        if (qqNumber == null || qqNumber.isBlank()) return null;
        String baseUrl = onebotApiUrl != null && !onebotApiUrl.isBlank() ? onebotApiUrl : napcatApiUrl;
        CloseableHttpClient httpClient = this.httpClient;
        HttpPost httpPost = new HttpPost(baseUrl + "/get_stranger_info");
        httpPost.setHeader("Content-Type", "application/json");
        httpPost.setHeader("Authorization", "Bearer " + napcatToken);

        ObjectNode body = objectMapper.createObjectNode();
        try {
            body.put("user_id", Long.parseLong(qqNumber));
        } catch (NumberFormatException e) {
            body.put("user_id", qqNumber);
        }
        body.put("no_cache", false);
        httpPost.setEntity(new StringEntity(body.toString(), java.nio.charset.StandardCharsets.UTF_8));

        try (CloseableHttpResponse response = httpClient.execute(httpPost)) {
            String responseStr = new String(response.getEntity().getContent().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
            log.debug("获取QQ{}陌生人信息响应: {}", qqNumber, responseStr.length() > 300 ? responseStr.substring(0, 300) + "..." : responseStr);

            JsonNode json = objectMapper.readTree(responseStr);
            if (json.has("status") && "ok".equals(json.get("status").asText()) && json.has("data")) {
                JsonNode data = json.get("data");
                if (data.has("nickname") && !data.get("nickname").asText().isBlank()) {
                    return data.get("nickname").asText();
                }
            }
        } catch (Exception e) {
            log.warn("获取QQ陌生人信息失败 (qqNumber={}): {}", qqNumber, e.getMessage());
        }
        return null;
    }

    /**
     * 获取群列表
     */
    public ArrayNode getGroupList() throws Exception {
        String baseUrl = onebotApiUrl != null && !onebotApiUrl.isBlank() ? onebotApiUrl : napcatApiUrl;
        CloseableHttpClient httpClient = this.httpClient;
        HttpPost httpPost = new HttpPost(baseUrl + "/get_group_list");
        httpPost.setHeader("Content-Type", "application/json");
        httpPost.setHeader("Authorization", "Bearer " + napcatToken);

        ObjectNode body = objectMapper.createObjectNode();
        body.put("no_cache", false);
        httpPost.setEntity(new StringEntity(body.toString()));

        try (CloseableHttpResponse response = httpClient.execute(httpPost)) {
            BufferedReader reader = new BufferedReader(
                new InputStreamReader(response.getEntity().getContent())
            );
            StringBuilder responseContent = new StringBuilder();
            String line;
            while ((line = reader.readLine()) != null) {
                responseContent.append(line);
            }
            String responseStr = responseContent.toString();
            log.debug("获取群列表响应: {}", responseStr);

            JsonNode json = objectMapper.readTree(responseStr);
            if ("ok".equals(json.get("status").asText()) && json.has("data")) {
                return (ArrayNode) json.get("data");
            }
            return objectMapper.createArrayNode();
        }
    }

    /**
     * 获取合并转发消息详情
     */
    public ArrayNode getForwardMsg(String forwardId) {
        if (forwardId == null || forwardId.isBlank()) {
            return objectMapper.createArrayNode();
        }
        String baseUrl = onebotApiUrl != null && !onebotApiUrl.isBlank() ? onebotApiUrl : napcatApiUrl;
        CloseableHttpClient httpClient = this.httpClient;

        // OneBot 11 标准参数是 message_id，部分实现也支持 id
        String[][] paramKeys = {{"message_id", forwardId}, {"id", forwardId}};
        for (String[] param : paramKeys) {
            try {
                HttpPost httpPost = new HttpPost(baseUrl + "/get_forward_msg");
                httpPost.setHeader("Content-Type", "application/json");
                httpPost.setHeader("Authorization", "Bearer " + napcatToken);

                ObjectNode body = objectMapper.createObjectNode();
                body.put(param[0], param[1]);
                httpPost.setEntity(new StringEntity(body.toString()));

                try (CloseableHttpResponse response = httpClient.execute(httpPost)) {
                    BufferedReader reader = new BufferedReader(
                        new InputStreamReader(response.getEntity().getContent())
                    );
                    StringBuilder responseContent = new StringBuilder();
                    String line;
                    while ((line = reader.readLine()) != null) {
                        responseContent.append(line);
                    }
                    String responseStr = responseContent.toString();
                    log.debug("获取合并转发消息详情响应 ({}={}): {}", param[0], forwardId,
                            responseStr.length() > 500 ? responseStr.substring(0, 500) + "..." : responseStr);

                    JsonNode json = objectMapper.readTree(responseStr);
                    if ("ok".equals(json.get("status").asText()) && json.has("data")) {
                        ObjectNode data = (ObjectNode) json.get("data");
                        if (data != null && data.has("messages")) {
                            ArrayNode messages = (ArrayNode) data.get("messages");
                            if (messages != null && !messages.isEmpty()) {
                                return normalizeForwardMessages(messages);
                            }
                        }
                    }
                }
            } catch (Exception e) {
                log.error("获取合并转发消息详情失败 ({}={}): {}", param[0], forwardId, e.getMessage());
            }
        }
        return objectMapper.createArrayNode();
    }

    /**
     * 从 NapCat 上报的 payload 的 message 数组中提取合并转发消息的子消息。
     * 当 NapCat 配置 parseMultMsg=true 时，forward 类型的 segment 的 data.content 中
     * 会包含解析后的子消息数组。
     */
    public ArrayNode extractForwardMessagesFromPayload(ObjectNode payload) {
        if (payload == null) {
            return null;
        }
        // 1. 优先从 message 数组提取 (OneBot 11 标准格式)
        ArrayNode messageArray = (ArrayNode) payload.get("message");
        if (messageArray != null && !messageArray.isEmpty()) {
            for (int i = 0; i < messageArray.size(); i++) {
                ObjectNode segment = (ObjectNode) messageArray.get(i);
                if (segment == null) {
                    continue;
                }
                if ("forward".equals(segment.get("type").asText())) {
                    ObjectNode data = (ObjectNode) segment.get("data");
                    if (data != null) {
                        ArrayNode content = (ArrayNode) data.get("content");
                        if (content != null && !content.isEmpty()) {
                            return normalizeForwardMessages(content);
                        }
                    }
                }
            }
        }
        // 2. 回退:从 elements 数组提取 (NapCat 原生格式, elementType=5 表示合并转发)
        ArrayNode elements = (ArrayNode) payload.get("elements");
        if (elements != null && !elements.isEmpty()) {
            for (int i = 0; i < elements.size(); i++) {
                ObjectNode element = (ObjectNode) elements.get(i);
                if (element == null) {
                    continue;
                }
                if (element.has("elementType") && element.get("elementType").asInt() == 5) {
                    // forwardElement 包含转发消息内容
                    ObjectNode forwardElement = (ObjectNode) element.get("forwardElement");
                    if (forwardElement == null) {
                        forwardElement = element; // 部分版本数据可能直接在元素上
                    }
                    if (forwardElement != null) {
                        ArrayNode content = (ArrayNode) forwardElement.get("content");
                        if (content != null && !content.isEmpty()) {
                            log.info("从 elements 数组解析到合并转发消息详情, 共 {} 条子消息", content.size());
                            return normalizeForwardMessages(content);
                        }
                    }
                }
            }
        }
        return null;
    }

    /**
     * 将 NapCat 返回的合并转发消息数组转换为前端期望的统一格式。
     * 统一字段：id, userQq, userNickname, sendTime(毫秒时间戳), content, messageType。
     */
    public ArrayNode normalizeForwardMessages(ArrayNode rawMessages) {
        ArrayNode result = objectMapper.createArrayNode();
        if (rawMessages == null) {
            return result;
        }
        for (int i = 0; i < rawMessages.size(); i++) {
            ObjectNode raw = (ObjectNode) rawMessages.get(i);
            if (raw == null) continue;

            ObjectNode normalized = objectMapper.createObjectNode();
            // 消息ID
            JsonNode msgIdObj = raw.get("message_id");
            if (msgIdObj == null) msgIdObj = raw.get("msgId");
            if (msgIdObj == null) msgIdObj = raw.get("real_id");
            normalized.put("id", msgIdObj != null ? msgIdObj.asText() : ("forward-msg-" + i));

            // 发送者信息
            ObjectNode sender = (ObjectNode) raw.get("sender");
            if (sender != null) {
                JsonNode userIdObj = sender.get("user_id");
                if (userIdObj == null) userIdObj = sender.get("userId");
                normalized.put("userQq", userIdObj != null ? userIdObj.asText() : "");
                normalized.put("userNickname", sender.has("nickname") ? sender.get("nickname").asText() : "");
            } else {
                normalized.put("userQq", "");
                normalized.put("userNickname", raw.has("nickname") ? raw.get("nickname").asText() : "");
            }

            // 时间：NapCat 通常返回秒级时间戳，前端 JS Date 需要毫秒
            long timeSeconds = raw.has("time") ? raw.get("time").asLong() : 0;
            if (timeSeconds == 0 && raw.has("timestamp")) timeSeconds = raw.get("timestamp").asLong();
            if (timeSeconds != 0) {
                normalized.put("sendTime", timeSeconds * 1000);
                normalized.put("timestamp", timeSeconds * 1000);
            }

            // 内容：优先 raw_message，其次从 message 数组构造
            String content = raw.has("raw_message") ? raw.get("raw_message").asText() : null;
            // 嵌套合并转发的子消息可能位于 data.content 中
            ArrayNode childMessageArray = (ArrayNode) raw.get("message");
            if (childMessageArray == null || childMessageArray.isEmpty()) {
                ObjectNode data = (ObjectNode) raw.get("data");
                if (data != null) {
                    childMessageArray = (ArrayNode) data.get("content");
                }
            }
            if (content == null || content.isEmpty()) {
                content = buildRawMessageFromArray(childMessageArray);
            }
            normalized.put("content", content != null ? content : "");
            String messageType = resolveForwardMessageType(content);
            normalized.put("messageType", messageType);

            // 嵌套合并转发：从 message 数组或 data.content 中递归解析子消息
            if ("FORWARD".equals(messageType) && childMessageArray != null && !childMessageArray.isEmpty()) {
                ArrayNode nestedForwardMessages = null;
                ObjectNode firstChild = (ObjectNode) childMessageArray.get(0);
                // 子数组元素如果是 segment（有 type 字段），需要先提取 forward segment 的 data.content
                if (firstChild != null && firstChild.has("type")) {
                    for (int j = 0; j < childMessageArray.size(); j++) {
                        ObjectNode seg = (ObjectNode) childMessageArray.get(j);
                        if (seg != null && "forward".equals(seg.get("type").asText())) {
                            ObjectNode segData = (ObjectNode) seg.get("data");
                            if (segData != null) {
                                ArrayNode segContent = (ArrayNode) segData.get("content");
                                if (segContent != null && !segContent.isEmpty()) {
                                    nestedForwardMessages = normalizeForwardMessages(segContent);
                                    break;
                                }
                            }
                        }
                    }
                } else {
                    // 子数组元素已经是完整 message 对象
                    nestedForwardMessages = normalizeForwardMessages(childMessageArray);
                }
                if (nestedForwardMessages != null && !nestedForwardMessages.isEmpty()) {
                    normalized.set("forwardMessages", nestedForwardMessages);
                }
            }

            result.add(normalized);
        }
        return result;
    }

    /**
     * 下载合并转发子消息中的远程媒体到本地，并在子消息对象中补充 localUrl 字段。
     * 递归处理嵌套的合并转发消息。
     */
    public void downloadForwardMediaToLocal(ArrayNode forwardMessages, String groupId) {
        if (forwardMessages == null || forwardMessages.isEmpty() || groupId == null || groupId.isBlank()) {
            return;
        }
        for (int i = 0; i < forwardMessages.size(); i++) {
            ObjectNode msg = (ObjectNode) forwardMessages.get(i);
            if (msg == null) continue;
            String type = msg.has("messageType") ? msg.get("messageType").asText() : "";
            String content = msg.has("content") ? msg.get("content").asText() : "";

            String localUrl = null;
            if (content != null && !content.isBlank()) {
                try {
                    switch (type) {
                        case "IMAGE":
                            localUrl = mediaDownloadService.downloadMediaToLocal(content, groupId, "images", ".jpg", null, true);
                            break;
                        case "VIDEO":
                            localUrl = mediaDownloadService.downloadMediaToLocal(content, groupId, "video", ".mp4", null, true);
                            break;
                        case "VOICE":
                        case "AUDIO":
                        case "RECORD":
                            localUrl = mediaDownloadService.downloadMediaToLocal(content, groupId, "voice", ".amr", null, true);
                            break;
                        default:
                            break;
                    }
                } catch (Exception e) {
                    log.error("下载合并转发子消息媒体失败 ({}): {}", type, e.getMessage());
                }
            }
            if (localUrl != null && !localUrl.isBlank()) {
                msg.put("localUrl", localUrl);
            }

            // 递归处理嵌套合并转发
            if ("FORWARD".equals(type)) {
                ArrayNode nested = (ArrayNode) msg.get("forwardMessages");
                if (nested != null && !nested.isEmpty()) {
                    downloadForwardMediaToLocal(nested, groupId);
                }
            }
        }
    }

    /**
     * 从 OneBot 11 message 数组拼接成 raw_message 风格字符串（简单兜底）。
     */
    private String buildRawMessageFromArray(ArrayNode messageArray) {
        if (messageArray == null || messageArray.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < messageArray.size(); i++) {
            ObjectNode segment = (ObjectNode) messageArray.get(i);
            if (segment == null) continue;
            String type = segment.has("type") ? segment.get("type").asText() : "";
            ObjectNode data = (ObjectNode) segment.get("data");
            if (data == null) continue;
            switch (type) {
                case "text":
                    sb.append(data.has("text") ? data.get("text").asText() : "");
                    break;
                case "at":
                    sb.append("[CQ:at,qq=").append(data.has("qq") ? data.get("qq").asText() : "").append("]");
                    break;
                case "image":
                    sb.append("[CQ:image,file=").append(data.has("file") ? data.get("file").asText() : "").append(",url=").append(data.has("url") ? data.get("url").asText() : "").append("]");
                    break;
                case "video":
                    sb.append("[CQ:video,file=").append(data.has("file") ? data.get("file").asText() : "").append(",url=").append(data.has("url") ? data.get("url").asText() : "").append("]");
                    break;
                case "record":
                case "voice":
                    sb.append("[CQ:record,file=").append(data.has("file") ? data.get("file").asText() : "").append("]");
                    break;
                case "face":
                    sb.append("[CQ:face,id=").append(data.has("id") ? data.get("id").asText() : "").append("]");
                    break;
                case "forward":
                    sb.append("[CQ:forward,id=").append(data.has("id") ? data.get("id").asText() : "").append("]");
                    break;
                case "reply":
                    sb.append("[CQ:reply,id=").append(data.has("id") ? data.get("id").asText() : "").append("]");
                    break;
                default:
                    sb.append("[").append(type).append("]");
                    break;
            }
        }
        return sb.toString();
    }

    /**
     * 根据内容中的 CQ 码判断消息类型，供合并转发子消息使用。
     */
    private String resolveForwardMessageType(String content) {
        if (content == null || content.isEmpty()) return "TEXT";
        if (content.contains("[CQ:image")) return "IMAGE";
        if (content.contains("[CQ:video")) return "VIDEO";
        if (content.contains("[CQ:record") || content.contains("[CQ:voice")) return "VOICE";
        if (content.contains("[CQ:forward")) return "FORWARD";
        if (content.contains("[CQ:reply")) return "REPLY";
        if (content.contains("[CQ:face")) return "FACE";
        return "TEXT";
    }

    /**
     * 通过 OneBot 11 get_file API 获取文件的实际下载地址或本地路径。
     * 用于视频/语音等 QQ 客户端本地缓存文件无法直接访问的场景。
     *
     * @param fileId 消息段中的 file 字段值
     * @return data 节点（可能包含 file/file_name/file_size/base64/url），失败返回 null
     */
    public JsonNode getFile(String fileId) {
        if (fileId == null || fileId.isBlank()) {
            return null;
        }
        String baseUrl = onebotApiUrl != null && !onebotApiUrl.isBlank() ? onebotApiUrl : napcatApiUrl;
        CloseableHttpClient httpClient = this.httpClient;
        HttpPost httpPost = new HttpPost(baseUrl + "/get_file");
        httpPost.setHeader("Content-Type", "application/json");
        httpPost.setHeader("Authorization", "Bearer " + napcatToken);

        ObjectNode body = objectMapper.createObjectNode();
        body.put("file_id", fileId);
        httpPost.setEntity(new StringEntity(body.toString(), java.nio.charset.StandardCharsets.UTF_8));

        try (CloseableHttpResponse response = httpClient.execute(httpPost)) {
            BufferedReader reader = new BufferedReader(
                new InputStreamReader(response.getEntity().getContent(), java.nio.charset.StandardCharsets.UTF_8)
            );
            StringBuilder responseContent = new StringBuilder();
            String line;
            while ((line = reader.readLine()) != null) {
                responseContent.append(line);
            }
            String responseStr = responseContent.toString();
            JsonNode json = objectMapper.readTree(responseStr);
            if ("ok".equals(json.path("status").asText()) && json.has("data")) {
                return json.get("data");
            }
            log.warn("get_file 返回非预期: fileId={}, response={}", fileId,
                    responseStr.length() > 300 ? responseStr.substring(0, 300) : responseStr);
        } catch (Exception e) {
            log.error("get_file 调用失败 (fileId={}): {}", fileId, e.getMessage());
        }
        return null;
    }

    /**
     * 获取群历史消息
     */
    public ArrayNode getGroupMessageHistory(long groupId, int count) throws Exception {
        String baseUrl = onebotApiUrl != null && !onebotApiUrl.isBlank() ? onebotApiUrl : napcatApiUrl;
        CloseableHttpClient httpClient = this.httpClient;
        HttpPost httpPost = new HttpPost(baseUrl + "/get_group_msg_history");
        httpPost.setHeader("Content-Type", "application/json");
        httpPost.setHeader("Authorization", "Bearer " + napcatToken);

        ObjectNode body = objectMapper.createObjectNode();
        body.put("group_id", groupId);
        body.put("count", count);
        httpPost.setEntity(new StringEntity(body.toString()));

        try (CloseableHttpResponse response = httpClient.execute(httpPost)) {
            BufferedReader reader = new BufferedReader(
                new InputStreamReader(response.getEntity().getContent())
            );
            StringBuilder responseContent = new StringBuilder();
            String line;
            while ((line = reader.readLine()) != null) {
                responseContent.append(line);
            }
            String responseStr = responseContent.toString();
            log.debug("获取群{}历史消息响应: {}", groupId, responseStr.length() > 200 ? responseStr.substring(0, 200) + "..." : responseStr);

            JsonNode json = objectMapper.readTree(responseStr);
            if ("ok".equals(json.get("status").asText()) && json.has("data")) {
                ObjectNode data = (ObjectNode) json.get("data");
                if (data.has("messages")) {
                    return (ArrayNode) data.get("messages");
                }
            }
            return objectMapper.createArrayNode();
        }
    }

    /**
     * 发送私聊消息到指定QQ号
     * @param qqNumber 目标QQ号
     * @param message 消息内容
     * @return 是否发送成功
     */
    public boolean sendPrivateMessage(String qqNumber, String message) {
        com.qqai.metrics.MetricsRecorder m = this.metrics;
        io.micrometer.core.instrument.Timer.Sample sample = m == null ? null : m.start();
        boolean ok = false;
        try {
            ok = doSendPrivateMessage(qqNumber, message);
            return ok;
        }
        finally {
            if (m != null) {
                m.stop(sample, "qqai.reply.send", ok ? "ok" : "error", "channel", "private");
            }
        }
    }

    private boolean doSendPrivateMessage(String qqNumber, String message) {
        if (qqNumber == null || qqNumber.isBlank() || message == null || message.isBlank()) {
            log.warn("发送私信参数为空: qqNumber={}, message={}", qqNumber, message);
            return false;
        }

        CloseableHttpClient httpClient = this.httpClient;
        HttpPost httpPost = new HttpPost(napcatApiUrl + "/send_private_msg?token=" + napcatToken);
        httpPost.setHeader("Content-Type", "application/json");
        httpPost.setHeader("Authorization", "Bearer " + napcatToken);
        httpPost.setHeader("token", napcatToken);

        ObjectNode body = objectMapper.createObjectNode();
        try {
            body.put("user_id", Long.parseLong(qqNumber));
        } catch (NumberFormatException e) {
            body.put("user_id", qqNumber);
        }

        body.put("message", message);

        try {
            httpPost.setEntity(new StringEntity(body.toString(), java.nio.charset.StandardCharsets.UTF_8));
            try (CloseableHttpResponse response = httpClient.execute(httpPost)) {
                BufferedReader reader = new BufferedReader(
                    new InputStreamReader(response.getEntity().getContent())
                );
                StringBuilder responseContent = new StringBuilder();
                String line;
                while ((line = reader.readLine()) != null) {
                    responseContent.append(line);
                }
                String responseStr = responseContent.toString();
                log.info("发送私信到QQ{}响应: {}", qqNumber, responseStr);

                JsonNode json = objectMapper.readTree(responseStr);
                boolean success = "ok".equals(json.get("status").asText());
                if (success) {
                    log.info("私信发送成功到QQ {}", qqNumber);
                } else {
                    log.warn("私信发送失败到QQ {}: {}", qqNumber, responseStr);
                }
                return success;
            }
        } catch (Exception e) {
            log.error("发送私信到QQ {} 异常: {}", qqNumber, e.getMessage());
            return false;
        }
    }

    /**
     * 发送群消息到指定 QQ 群（OneBot 11 {@code send_group_msg}）。
     *
     * <p>与 {@link #sendPrivateMessage(String, String)} 的差异：本方法用 <b>消息段数组</b>
     * （{@code [{"type":"text","data":{"text":...}}]}）而不是纯字符串发送。
     * OneBot 对字符串形式的 message 会解析其中的 CQ 码，而日报文本来自大模型输出，
     * 万一出现 {@code [CQ:at,qq=all]} 之类的内容会被当成指令执行；数组形式不做 CQ 解析，按纯文本发送。</p>
     *
     * <p>方法本身不抛异常：网络不可达 / NapCat 未登录 / 群号非法等一律以
     * {@code success=false} + {@code errorMessage} 返回，由调用方决定 HTTP 状态码。</p>
     *
     * @param groupId 目标群号
     * @param message 文本内容（不做 CQ 码解析）
     * @return 发送结果；成功时 {@link SendGroupMessageResult#getMessageId()} 为 NapCat 返回的
     *         {@code message_id}（NapCat 未返回时为 null）
     */
    /**
     * 给消息贴/取消 QQ 表情（OneBot 11 {@code set_msg_emoji_like}）。
     *
     * @return true = retcode 0；失败只记日志并返回 false，由调用方决定 HTTP 码
     */
    public boolean setMessageEmojiLike(String messageId, String emojiId, boolean set) {
        if (messageId == null || messageId.isBlank() || emojiId == null || emojiId.isBlank()) return false;
        String baseUrl = onebotApiUrl != null && !onebotApiUrl.isBlank() ? onebotApiUrl : napcatApiUrl;
        HttpPost httpPost = new HttpPost(baseUrl + "/set_msg_emoji_like");
        httpPost.setHeader("Content-Type", "application/json");
        httpPost.setHeader("Authorization", "Bearer " + napcatToken);
        httpPost.setHeader("token", napcatToken);
        ObjectNode body = objectMapper.createObjectNode();
        try {
            body.put("message_id", Long.parseLong(messageId));
            body.put("emoji_id", emojiId);
            body.put("set", set);
            httpPost.setEntity(new StringEntity(objectMapper.writeValueAsString(body),
                    java.nio.charset.StandardCharsets.UTF_8));
            try (CloseableHttpResponse response = httpClient.execute(httpPost)) {
                String respBody = new String(response.getEntity().getContent().readAllBytes(),
                        java.nio.charset.StandardCharsets.UTF_8);
                JsonNode json = objectMapper.readTree(respBody);
                int retcode = json.path("retcode").asInt(-1);
                if (retcode != 0) {
                    log.warn("set_msg_emoji_like 失败 messageId={} emoji={} retcode={}", messageId, emojiId, retcode);
                }
                return retcode == 0;
            }
        } catch (Exception e) {
            log.warn("set_msg_emoji_like 异常 messageId={}: {}", messageId, e.getMessage());
            return false;
        }
    }

    /**
     * 发送合并转发（OneBot 11 {@code send_group_forward_msg}）。
     *
     * @param groupId 目标群
     * @param nodes   node 段数组，形如 {@code [{type:"node",data:{name,uin,content:[...]}}]}
     */
    public SendGroupMessageResult sendGroupForward(String groupId, ArrayNode nodes) {
        if (groupId == null || groupId.isBlank() || nodes == null || nodes.isEmpty()) {
            return new SendGroupMessageResult(false, null, "群号或转发内容为空");
        }
        String baseUrl = onebotApiUrl != null && !onebotApiUrl.isBlank() ? onebotApiUrl : napcatApiUrl;
        HttpPost httpPost = new HttpPost(baseUrl + "/send_group_forward_msg");
        httpPost.setHeader("Content-Type", "application/json");
        httpPost.setHeader("Authorization", "Bearer " + napcatToken);
        httpPost.setHeader("token", napcatToken);
        ObjectNode body = objectMapper.createObjectNode();
        try {
            body.put("group_id", Long.parseLong(groupId));
            body.set("messages", nodes);
            httpPost.setEntity(new StringEntity(objectMapper.writeValueAsString(body),
                    java.nio.charset.StandardCharsets.UTF_8));
            try (CloseableHttpResponse response = httpClient.execute(httpPost)) {
                String respBody = new String(response.getEntity().getContent().readAllBytes(),
                        java.nio.charset.StandardCharsets.UTF_8);
                JsonNode json = objectMapper.readTree(respBody);
                if (json.path("retcode").asInt(-1) == 0) {
                    String mid = json.path("data").path("message_id").asText(null);
                    return new SendGroupMessageResult(true, mid, null);
                }
                return new SendGroupMessageResult(false, null,
                        "OneBot 返回 retcode=" + json.path("retcode").asInt(-1));
            }
        } catch (Exception e) {
            log.warn("发送合并转发失败 groupId={}: {}", groupId, e.getMessage());
            return new SendGroupMessageResult(false, null, e.getClass().getSimpleName());
        }
    }

    public SendGroupMessageResult sendGroupMessage(String groupId, String message) {
        if (message == null || message.isEmpty()) {
            log.warn("发送群消息参数为空: groupId={}, messageLength=0", groupId);
            return new SendGroupMessageResult(false, null, "群号或消息内容为空");
        }
        // 单一文本段：与扩展前完全等价（同样的段顺序、同样的 auto_escape=false）；
        // 群号为空 / 段为空等情况由 sendGroupSegments 兜住，错误文案一致
        ArrayNode segments = objectMapper.createArrayNode();
        ObjectNode textSegment = objectMapper.createObjectNode();
        textSegment.put("type", "text");
        textSegment.putObject("data").put("text", message);
        segments.add(textSegment);
        return sendGroupSegments(groupId, segments);
    }

    /**
     * 用<b>消息段数组</b>发送群消息（OneBot 11 {@code send_group_msg} 的通用形态）。
     *
     * <p>「网页发送」的文本 / @ / 回复 / 图片都走这里：段顺序、段内容完全由调用方决定，
     * 本方法只负责拼 {@code {group_id, message:[...], auto_escape:false}} 并解析响应。
     * 数组形式不做 CQ 码解析，所以段里的文本按纯文本发送（日报文本含 {@code [CQ:...]} 也不会被当指令执行）。</p>
     *
     * <p>方法本身不抛异常：网络不可达 / NapCat 未登录 / 群号非法等一律以
     * {@code success=false} + {@code errorMessage} 返回，由调用方决定 HTTP 状态码。</p>
     *
     * @param groupId  目标群号
     * @param segments 消息段数组（如 {@code [{"type":"reply","data":{"id":"100602"}}]}）；空数组视为参数错误
     * @return 发送结果；成功时 {@link SendGroupMessageResult#getMessageId()} 为 NapCat 返回的
     *         {@code message_id}（NapCat 未返回时为 null）
     */
    public SendGroupMessageResult sendGroupSegments(String groupId, ArrayNode segments) {
        com.qqai.metrics.MetricsRecorder m = this.metrics;
        io.micrometer.core.instrument.Timer.Sample sample = m == null ? null : m.start();
        SendGroupMessageResult result = null;
        try {
            result = doSendGroupSegments(groupId, segments);
            return result;
        }
        finally {
            if (m != null) {
                m.stop(sample, "qqai.reply.send", result != null && result.isSuccess() ? "ok" : "error", "channel", "group");
            }
        }
    }

    private SendGroupMessageResult doSendGroupSegments(String groupId, ArrayNode segments) {
        if (groupId == null || groupId.isBlank() || segments == null || segments.isEmpty()) {
            log.warn("发送群消息段参数为空: groupId={}, segmentCount={}", groupId, segments == null ? 0 : segments.size());
            return new SendGroupMessageResult(false, null, "群号或消息内容为空");
        }

        String baseUrl = onebotApiUrl != null && !onebotApiUrl.isBlank() ? onebotApiUrl : napcatApiUrl;
        CloseableHttpClient httpClient = this.httpClient;
        HttpPost httpPost = new HttpPost(baseUrl + "/send_group_msg");
        httpPost.setHeader("Content-Type", "application/json");
        httpPost.setHeader("Authorization", "Bearer " + napcatToken);
        httpPost.setHeader("token", napcatToken);

        ObjectNode body = objectMapper.createObjectNode();
        try {
            body.put("group_id", Long.parseLong(groupId));
        } catch (NumberFormatException e) {
            body.put("group_id", groupId);
        }
        body.set("message", segments);
        body.put("auto_escape", false);

        try {
            httpPost.setEntity(new StringEntity(body.toString(), java.nio.charset.StandardCharsets.UTF_8));
            try (CloseableHttpResponse response = httpClient.execute(httpPost)) {
                String responseStr = new String(response.getEntity().getContent().readAllBytes(),
                        java.nio.charset.StandardCharsets.UTF_8);
                log.info("发送群消息到群{}响应({} 段): {}", groupId, segments.size(),
                        responseStr.length() > 500 ? responseStr.substring(0, 500) + "..." : responseStr);

                JsonNode json = objectMapper.readTree(responseStr);
                boolean success = "ok".equals(json.path("status").asText());
                String messageId = extractMessageId(json);

                if (success) {
                    log.info("群消息发送成功 groupId={}, messageId={}", groupId, messageId);
                    return new SendGroupMessageResult(true, messageId, null);
                }
                String detail = describeSendFailure(json);
                log.warn("群消息发送失败 groupId={}, detail={}", groupId, detail);
                return new SendGroupMessageResult(false, messageId, detail);
            }
        } catch (Exception e) {
            log.error("发送群消息到群{}异常: {}", groupId, e.getMessage());
            return new SendGroupMessageResult(false, null, e.getClass().getSimpleName() + ": " + e.getMessage());
        }
    }

    /**
     * 上传本地文件到群文件（OneBot 11 / NapCat {@code upload_group_file}）。
     *
     * <p><b>文件必须位于 NapCat 能读到的本机路径</b>（当前部署下后端与 NapCat 同机），
     * 传的是绝对路径；NapCat 的 {@code timeout.uploadSpeedKBps} 会限制实际上传速率。</p>
     *
     * <p>方法本身不抛异常，失败以结果对象表达。与 {@link SendGroupMessageResult} 的区别：
     * 这里额外带 {@link UploadGroupFileResult#getStatusCode()}（HTTP 状态码，0 表示未拿到响应），
     * 便于调用方区分「NapCat 没起来 / 没登录（非 200）」与「上传被拒绝（200 但 status≠ok）」。</p>
     *
     * @param groupId       目标群号
     * @param localFilePath 本地绝对路径
     * @param fileName      群文件里展示的文件名（通常为原始文件名）
     */
    /**
     * 群内戳一戳。NapCat 用 {@code send_group_poke}；SnowLuma 只实现了 {@code group_poke}，
     * 所以先试标准动作，遇到 unknown action 再回退。
     */
    public boolean sendGroupPoke(String groupId, String userId) {
        if (groupId == null || groupId.isBlank() || userId == null || userId.isBlank()) return false;
        String baseUrl = onebotApiUrl != null && !onebotApiUrl.isBlank() ? onebotApiUrl : napcatApiUrl;
        for (String action : new String[]{"send_group_poke", "group_poke"}) {
            HttpPost httpPost = new HttpPost(baseUrl + "/" + action);
            httpPost.setHeader("Content-Type", "application/json");
            httpPost.setHeader("Authorization", "Bearer " + napcatToken);
            httpPost.setHeader("token", napcatToken);
            ObjectNode body = objectMapper.createObjectNode();
            try {
                body.put("group_id", Long.parseLong(groupId));
            } catch (NumberFormatException e) {
                body.put("group_id", groupId);
            }
            body.put("user_id", userId);
            try {
                httpPost.setEntity(new StringEntity(body.toString(), java.nio.charset.StandardCharsets.UTF_8));
                try (CloseableHttpResponse response = httpClient.execute(httpPost)) {
                    String respBody = new String(response.getEntity().getContent().readAllBytes(),
                            java.nio.charset.StandardCharsets.UTF_8);
                    JsonNode json = objectMapper.readTree(respBody);
                    int retcode = json.path("retcode").asInt(-1);
                    String wording = json.path("wording").asText("");
                    if (retcode == 0) {
                        return true;
                    }
                    boolean unknownAction = retcode == 1404 || wording.contains("unknown action");
                    if (!unknownAction) {
                        log.warn("戳一戳失败 groupId={} userId={} action={} retcode={} wording={}",
                                groupId, userId, action, retcode, wording);
                        return false;
                    }
                }
            } catch (Exception e) {
                log.warn("戳一戳异常 action={}: {}", action, e.getMessage());
                return false;
            }
        }
        return false;
    }

    /** 私聊发文件（OneBot {@code upload_private_file}）。 */
    public UploadGroupFileResult uploadPrivateFile(String qq, String localFilePath, String fileName) {
        if (qq == null || qq.isBlank() || localFilePath == null || localFilePath.isBlank()) {
            return new UploadGroupFileResult(false, null, null, -1, "QQ 号或文件路径为空");
        }
        File file = new File(localFilePath);
        if (!file.isFile()) {
            return new UploadGroupFileResult(false, null, null, -1, "本地文件不存在");
        }
        String displayName = (fileName == null || fileName.isBlank()) ? file.getName() : fileName;
        String baseUrl = onebotApiUrl != null && !onebotApiUrl.isBlank() ? onebotApiUrl : napcatApiUrl;
        HttpPost httpPost = new HttpPost(baseUrl + "/upload_private_file");
        httpPost.setHeader("Content-Type", "application/json");
        httpPost.setHeader("Authorization", "Bearer " + napcatToken);
        httpPost.setHeader("token", napcatToken);
        ObjectNode body = objectMapper.createObjectNode();
        try {
            body.put("user_id", Long.parseLong(qq));
        } catch (NumberFormatException e) {
            body.put("user_id", qq);
        }
        body.put("file", file.getAbsolutePath());
        body.put("name", displayName);
        try {
            httpPost.setEntity(new StringEntity(body.toString(), java.nio.charset.StandardCharsets.UTF_8));
            try (CloseableHttpResponse response = httpClient.execute(httpPost)) {
                int statusCode = response.getCode();
                String responseStr = new String(response.getEntity().getContent().readAllBytes(),
                        java.nio.charset.StandardCharsets.UTF_8);
                JsonNode json = objectMapper.readTree(responseStr);
                boolean success = "ok".equals(json.path("status").asText());
                String messageId = extractMessageId(json);
                if (success) {
                    log.info("私聊文件上传成功 qq={}, name={}, size={}", qq, displayName, file.length());
                    return new UploadGroupFileResult(true, messageId, displayName, statusCode, null);
                }
                String detail = describeSendFailure(json);
                if (detail == null) detail = "HTTP " + statusCode;
                log.warn("私聊文件上传失败 qq={}, name={}, detail={}", qq, displayName, detail);
                return new UploadGroupFileResult(false, messageId, displayName, statusCode, detail);
            }
        } catch (Exception e) {
            log.error("私聊文件上传异常 qq={}: {}", qq, e.getMessage());
            return new UploadGroupFileResult(false, null, displayName, 0,
                    e.getClass().getSimpleName() + ": " + e.getMessage());
        }
    }

    public UploadGroupFileResult uploadGroupFile(String groupId, String localFilePath, String fileName) {
        if (groupId == null || groupId.isBlank() || localFilePath == null || localFilePath.isBlank()) {
            log.warn("上传群文件参数为空: groupId={}, localFilePath={}", groupId, localFilePath);
            return new UploadGroupFileResult(false, null, null, -1, "群号或文件路径为空");
        }
        File file = new File(localFilePath);
        if (!file.isFile()) {
            log.warn("上传群文件失败，本地文件不存在: {}", localFilePath);
            return new UploadGroupFileResult(false, null, null, -1, "本地文件不存在");
        }
        String displayName = (fileName == null || fileName.isBlank()) ? file.getName() : fileName;

        String baseUrl = onebotApiUrl != null && !onebotApiUrl.isBlank() ? onebotApiUrl : napcatApiUrl;
        CloseableHttpClient httpClient = this.httpClient;
        HttpPost httpPost = new HttpPost(baseUrl + "/upload_group_file");
        httpPost.setHeader("Content-Type", "application/json");
        httpPost.setHeader("Authorization", "Bearer " + napcatToken);
        httpPost.setHeader("token", napcatToken);

        ObjectNode body = objectMapper.createObjectNode();
        try {
            body.put("group_id", Long.parseLong(groupId));
        } catch (NumberFormatException e) {
            body.put("group_id", groupId);
        }
        body.put("file", file.getAbsolutePath());
        body.put("name", displayName);

        try {
            httpPost.setEntity(new StringEntity(body.toString(), java.nio.charset.StandardCharsets.UTF_8));
            try (CloseableHttpResponse response = httpClient.execute(httpPost)) {
                int statusCode = response.getCode();
                String responseStr = new String(response.getEntity().getContent().readAllBytes(),
                        java.nio.charset.StandardCharsets.UTF_8);
                log.info("上传群文件到群{}响应(HTTP {}): {}", groupId, statusCode,
                        responseStr.length() > 500 ? responseStr.substring(0, 500) + "..." : responseStr);

                JsonNode json = objectMapper.readTree(responseStr);
                boolean success = "ok".equals(json.path("status").asText());
                String messageId = extractMessageId(json);
                if (success) {
                    log.info("群文件上传成功 groupId={}, name={}, size={}", groupId, displayName, file.length());
                    return new UploadGroupFileResult(true, messageId, displayName, statusCode, null);
                }
                String detail = describeSendFailure(json);
                if (detail == null) {
                    detail = "HTTP " + statusCode;
                }
                log.warn("群文件上传失败 groupId={}, name={}, detail={}", groupId, displayName, detail);
                return new UploadGroupFileResult(false, messageId, displayName, statusCode, detail);
            }
        } catch (Exception e) {
            log.error("上传群文件到群{}异常: {}", groupId, e.getMessage());
            return new UploadGroupFileResult(false, null, displayName, 0,
                    e.getClass().getSimpleName() + ": " + e.getMessage());
        }
    }

    /** 解析响应里的 message_id（通常在 {@code data.message_id}，个别实现直接放在顶层）；取不到返回 null */
    private String extractMessageId(JsonNode json) {
        if (json == null) {
            return null;
        }
        JsonNode data = json.get("data");
        if (data != null && data.hasNonNull("message_id")) {
            return data.get("message_id").asText();
        }
        if (json.hasNonNull("message_id")) {
            return json.get("message_id").asText();
        }
        return null;
    }

    /** 从 NapCat 失败响应中提取可读原因（message/wording/msg/error，其次 retcode）；取不到返回 null */
    private String describeSendFailure(JsonNode json) {
        if (json == null) {
            return null;
        }
        for (String field : new String[]{"message", "wording", "msg", "error"}) {
            JsonNode node = json.get(field);
            if (node != null && !node.isNull() && !node.asText("").isBlank()) {
                return node.asText().trim();
            }
        }
        if (json.hasNonNull("retcode")) {
            return "retcode=" + json.get("retcode").asText();
        }
        return null;
    }

    /**
     * 群消息发送结果（同 {@code FilePurgeService.PurgeResult} 的写法：方法不抛异常，用结果对象表达失败）。
     */
    public static class SendGroupMessageResult {
        private final boolean success;
        private final String messageId;
        private final String errorMessage;

        public SendGroupMessageResult(boolean success, String messageId, String errorMessage) {
            this.success = success;
            this.messageId = messageId;
            this.errorMessage = errorMessage;
        }

        public boolean isSuccess() { return success; }

        /** NapCat 返回的 message_id；成功但 NapCat 未返回该字段时为 null */
        public String getMessageId() { return messageId; }

        /** 失败原因（成功时为 null） */
        public String getErrorMessage() { return errorMessage; }
    }

    /**
     * 群文件上传结果（与 {@link SendGroupMessageResult} 同风格：方法不抛异常，用结果对象表达失败）。
     */
    public static class UploadGroupFileResult {
        private final boolean success;
        private final String messageId;
        private final String fileName;
        private final int statusCode;
        private final String errorMessage;

        public UploadGroupFileResult(boolean success, String messageId, String fileName,
                                     int statusCode, String errorMessage) {
            this.success = success;
            this.messageId = messageId;
            this.fileName = fileName;
            this.statusCode = statusCode;
            this.errorMessage = errorMessage;
        }

        public boolean isSuccess() { return success; }

        /** NapCat 返回的 message_id；未返回该字段时为 null（群文件上传通常不返回） */
        public String getMessageId() { return messageId; }

        /** 群文件里展示的文件名 */
        public String getFileName() { return fileName; }

        /** NapCat 的 HTTP 状态码；0 表示请求根本没拿到响应（进程未启动 / 连接被拒） */
        public int getStatusCode() { return statusCode; }

        /** 失败原因（成功时为 null） */
        public String getErrorMessage() { return errorMessage; }
    }
}
