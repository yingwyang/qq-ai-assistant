package com.qqai.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.qqai.exception.BizException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.RestTemplate;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 管理后台「AstrBot 配置」服务：读写 AstrBot 的提供商（provider_sources）、模型（provider[]）、
 * 配置档案（config-profiles），并维护本系统的摘要模型。
 *
 * <p><b>为什么走 AstrBot 自己的开放 API 而不是改 cmd_config.json</b>：AstrBot 4.28 的
 * {@code /api/v1/provider-sources}、{@code /api/v1/providers}、{@code /api/v1/config-profiles}
 * 用我们现成的 API Key 即可调用（实测 200），并且服务端会**热重载**配置；
 * 直接改文件既不会触发热重载，还会被 AstrBot 下次保存覆盖。实测这些接口都不需要 WebUI 的 JWT。</p>
 *
 * <p><b>密钥安全</b>：AstrBot 的列表接口会返回明文 key。本服务只向前端返回
 * {@link #maskKey(String)} 后的缩写（如 {@code sk-epzs…huf}）；编辑时 key 留空表示"不修改"，
 * 避免把掩码值写回配置（历史上就有"把掩码当 Bearer 用"导致 401 的坑）。</p>
 *
 * <p><b>配置档案的快照问题</b>：4.28 每份 {@code abconf_*} 都是整份配置的副本。旧档案里可能
 * 只有 SiliconFlow、或是没有 provider[]。{@link #syncProfiles} 把全局的 provider_sources/provider[]
 * 整套写进每份档案，并可统一改写主模型，先 dry-run 再 apply。</p>
 */
@Service
public class AstrBotAdminConfigService {

    private static final Logger log = LoggerFactory.getLogger(AstrBotAdminConfigService.class);

    /** 摘要模型对应的配置键（ConfigService 运行时配置，改完立即生效，见 AstrBotService#doChat） */
    public static final String SUMMARY_MODEL_KEY = "astrbot.summary-model";

    @Value("${astrbot.api-url}")
    private String astrBotApiUrl;

    @Value("${astrbot.token}")
    private String astrBotToken;

    /** 系统底座档案：删除它们会让人格/视觉链路缺档，先挡住 */
    @Value("${astrbot.vision-config-name:vision}")
    private String visionConfigName;

    @Value("${astrbot.vision-task-config-name:vision-task}")
    private String visionTaskConfigName;

    @Value("${astrbot.persona-text-base-profile:ray}")
    private String personaTextBaseProfile;

    private final RestTemplate restTemplate;
    private final ObjectMapper objectMapper;
    private final ConfigService configService;
    private final Environment environment;

    public AstrBotAdminConfigService(RestTemplate restTemplate,
                                     ObjectMapper objectMapper,
                                     ConfigService configService,
                                     Environment environment) {
        this.restTemplate = restTemplate;
        this.objectMapper = objectMapper;
        this.configService = configService;
        this.environment = environment;
    }

    // ======================================================================
    // 读：总览
    // ======================================================================

    /**
     * 管理页一次性拉取的清单：摘要模型 + 提供商 + 模型 + 配置档案。
     */
    public Map<String, Object> inventory() {
        JsonNode sources = listProviderSources();
        JsonNode providers = listProviders();
        JsonNode profiles = listConfigProfiles();

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("summary", summaryView(providers));
        result.put("sources", mapSources(sources, providers));
        result.put("providers", mapProviders(providers, sources));
        result.put("profiles", mapProfiles(profiles));
        return result;
    }

    /** 摘要模型视图：当前值 + 候选项（来自 AstrBot 已启用的模型） */
    public Map<String, Object> summaryView(JsonNode providers) {
        String configured = configService.getEffectiveValue(SUMMARY_MODEL_KEY);
        List<Map<String, Object>> candidates = new ArrayList<>();
        if (providers != null && providers.isArray()) {
            for (JsonNode provider : providers) {
                if (!provider.path("enable").asBoolean(false)) continue;
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("id", provider.path("id").asText());
                item.put("label", provider.path("model").asText(provider.path("id").asText()));
                item.put("sourceId", provider.path("provider_source_id").asText(""));
                item.put("enabled", true);
                item.put("modalities", textList(provider.path("modalities")));
                candidates.add(item);
            }
        }
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("model", configured.isBlank() ? null : configured);
        summary.put("effective", configured.isBlank() ? null : configured);
        summary.put("candidates", candidates);
        return summary;
    }

    /**
     * 设置摘要模型（写 ConfigService 运行时覆盖，立即生效、无需重启）。
     *
     * @param modelId 形如 {@code deepseek/deepseek-flash}；空字符串表示清除（交给档案默认模型）
     */
    public Map<String, Object> updateSummaryModel(String modelId) {
        String model = modelId == null ? "" : modelId.trim();
        if (!model.isEmpty()) {
            JsonNode providers = listProviders();
            boolean exists = false;
            boolean enabled = false;
            for (JsonNode provider : providers) {
                if (model.equals(provider.path("id").asText())) {
                    exists = true;
                    enabled = provider.path("enable").asBoolean(true);
                    break;
                }
            }
            if (!exists) {
                throw new BizException(400, "模型不存在或未在 AstrBot 配置中：" + model);
            }
            if (!enabled) {
                throw new BizException(400, "模型已被禁用，请先在 AstrBot 中启用或换一个模型：" + model);
            }
        }
        configService.updateConfig(Map.of(SUMMARY_MODEL_KEY, model));
        log.info("摘要模型已更新为 {}", model.isEmpty() ? "(档案默认)" : model);
        return summaryView(listProviders());
    }

    // ======================================================================
    // 写：提供商 provider_sources
    // ======================================================================

    /** 新增提供商（id/type/api_base/key/enable/timeout） */
    public void createSource(Map<String, Object> body) {
        String id = text(body.get("id"));
        String apiBase = text(body.get("apiBase"));
        if (id.isEmpty()) throw new BizException(400, "提供商 ID 不能为空");
        if (apiBase.isEmpty()) throw new BizException(400, "Base URL 不能为空");

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("id", id);
        payload.put("type", text(body.get("type")).isEmpty() ? "openai_chat_completion" : text(body.get("type")));
        payload.put("api_base", apiBase);
        String apiKey = text(body.get("apiKey"));
        payload.put("key", apiKey.isEmpty() ? List.of() : List.of(apiKey));
        payload.put("enable", body.get("enable") == null || Boolean.parseBoolean(String.valueOf(body.get("enable"))));
        payload.put("timeout", body.get("timeout") == null ? 120 : Integer.parseInt(String.valueOf(body.get("timeout"))));
        applyOpencodeGoHeaders(payload, apiBase, null);
        call(HttpMethod.POST, "/api/v1/provider-sources", payload);
    }

    /** 修改提供商：key 留空 = 不修改（前端拿到的是掩码，不能回写） */
    public void updateSource(Map<String, Object> body) {
        String id = text(body.get("id"));
        if (id.isEmpty()) throw new BizException(400, "提供商 ID 不能为空");
        ObjectNode current = (ObjectNode) fetchProviderSource(id);

        if (body.get("apiBase") != null && !text(body.get("apiBase")).isEmpty()) {
            current.put("api_base", text(body.get("apiBase")));
        }
        String apiKey = text(body.get("apiKey"));
        if (!apiKey.isEmpty()) {
            ArrayNode keys = objectMapper.createArrayNode();
            keys.add(apiKey);
            current.set("key", keys);
        }
        if (body.get("enable") != null) current.put("enable", Boolean.parseBoolean(String.valueOf(body.get("enable"))));
        if (body.get("timeout") != null) current.put("timeout", Integer.parseInt(String.valueOf(body.get("timeout"))));

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("source_id", id);
        payload.putAll(objectMapper.convertValue(current, Map.class));
        applyOpencodeGoHeaders(payload, text(payload.get("api_base")), current.get("custom_headers"));
        call(HttpMethod.PUT, "/api/v1/provider-sources/by-id", payload);
    }

    /**
     * OpenCode Go 端点强制要求客户端带稳定会话头，否则直接 400：
     * "Request is missing x-opencode-session and cannot be routed efficiently"。
     * 这里给 opencode.ai/inference/go 的来源补上，并留一个能识别出来的 UA；
     * 用户自己配过的同名字段不覆盖。
     */
    private void applyOpencodeGoHeaders(Map<String, Object> payload, String apiBase, Object existingHeaders) {
        if (apiBase == null || !apiBase.contains("opencode.ai/inference/go")) {
            return;
        }
        Map<String, Object> headers = new LinkedHashMap<>();
        if (existingHeaders instanceof Map<?, ?> map) {
            map.forEach((k, v) -> {
                if (k != null && v != null) headers.put(String.valueOf(k), v);
            });
        }
        headers.putIfAbsent("x-opencode-session", "qqai-astrbot");
        headers.putIfAbsent("User-Agent", "qqai-astrbot/1.0");
        payload.put("custom_headers", headers);
    }

    /** 删除提供商：仍被模型引用时拒绝（避免一删就把所有模型打挂） */
    public void deleteSource(String id) {
        if (id == null || id.isBlank()) throw new BizException(400, "提供商 ID 不能为空");
        JsonNode providers = listProviders();
        long used = 0;
        for (JsonNode provider : providers) {
            String sourceOfProvider = providerSourceId(provider);
            if (id.equals(sourceOfProvider)) used++;
        }
        if (used > 0) {
            throw new BizException(400, "该提供商下还有 " + used + " 个模型，请先删除这些模型");
        }
        call(HttpMethod.DELETE, "/api/v1/provider-sources/by-id?source_id=" + encode(id), null);
    }

    // ======================================================================
    // 写：模型 provider[]
    // ======================================================================

    /** 新增模型：id 由 sourceId/model 组成（与 AstrBot 列表一致） */
    public void createProvider(Map<String, Object> body) {
        String sourceId = text(body.get("sourceId"));
        String model = text(body.get("model"));
        if (sourceId.isEmpty()) throw new BizException(400, "请选择所属提供商");
        if (model.isEmpty()) throw new BizException(400, "模型名不能为空");

        Map<String, Object> payload = new LinkedHashMap<>();
        // 注意：POST /providers 只认 provider_source_id（source_id 会被 to_dashboard_config 丢掉，
        // 结果是新建的模型没有来源、按来源删除/统计全对不上）
        payload.put("provider_source_id", sourceId);
        payload.put("id", sourceId + "/" + model);
        payload.put("model", model);
        payload.put("type", "openai_chat_completion");
        payload.put("enable", body.get("enable") == null || Boolean.parseBoolean(String.valueOf(body.get("enable"))));
        if (body.get("modalities") instanceof List<?> list && !list.isEmpty()) {
            payload.put("modalities", list);
        }
        call(HttpMethod.POST, "/api/v1/providers", payload);
    }

    /** 启停模型（AstrBot 侧实时生效） */
    public void setProviderEnabled(String id, boolean enabled) {
        if (id == null || id.isBlank()) throw new BizException(400, "模型 ID 不能为空");
        Map<String, Object> payload = Map.of("enabled", enabled);
        call(HttpMethod.PATCH, "/api/v1/providers/" + encodePath(id) + "/enabled", payload);
    }

    /**
     * 把「聊天面板里用户自己加的提供商」注入 AstrBot（provider_sources + 可选 provider[]）。
     *
     * <p>背景（2026-12-08 用户反馈）：面板的提供商只存进 {@code user_settings.providers}，
     * 只用于「从提供商拉取模型」，从没写进 AstrBot；于是 AstrBot 的模型列表里永远没有它，
     * 选了也用不上（adapter 下发 selected_provider 时 AstrBot 找不到来源）。</p>
     *
     * <p>规则：id 由名称 slug 化（小写、非字母数字转 '-'）；已存在则更新 base/key（掩码 key 不写）；
     * 不存在时必须有完整 key，否则拒绝——不往 AstrBot 里塞一个空 key 的坏来源。
     * models 可选：按 {@code <sourceId>/<model>} 建模型条目，已存在的跳过。</p>
     *
     * @return 结构化结果给前端展示（新建/更新/新增模型数）
     */
    public Map<String, Object> injectProvider(String rawId, String apiBase, String apiKey, List<String> models) {
        String id = normalizeSourceId(rawId);
        if (id.isEmpty()) {
            throw new BizException(400, "提供商 ID 不能为空（建议用全小写英文，如 opencode）");
        }
        if (apiBase == null || apiBase.isBlank()) {
            throw new BizException(400, "Base URL 不能为空");
        }
        assertPublicHttpUrl(apiBase);

        boolean maskedKey = apiKey == null || apiKey.isBlank() || apiKey.contains("****") || apiKey.contains("…");
        JsonNode sources = listProviderSources();
        boolean sourceExists = false;
        for (JsonNode node : sources) {
            if (id.equals(node.path("id").asText())) {
                sourceExists = true;
                break;
            }
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("id", id);
        if (sourceExists) {
            Map<String, Object> update = new LinkedHashMap<>();
            update.put("id", id);
            update.put("apiBase", apiBase);
            if (!maskedKey) {
                update.put("apiKey", apiKey);
            }
            updateSource(update);
            result.put("sourceAction", maskedKey ? "updated(base only, key kept)" : "updated");
        }
        else {
            if (apiKey == null || apiKey.isBlank() || maskedKey) {
                throw new BizException(400, "首次注入需要填写完整的 API Key（当前是掩码值）");
            }
            Map<String, Object> create = new LinkedHashMap<>();
            create.put("id", id);
            create.put("type", "openai_chat_completion");
            create.put("apiBase", apiBase);
            create.put("apiKey", apiKey);
            create.put("enable", true);
            createSource(create);
            result.put("sourceAction", "created");
        }

        JsonNode providers = listProviders();
        java.util.Set<String> existing = new java.util.HashSet<>();
        for (JsonNode node : providers) {
            existing.add(node.path("id").asText());
        }
        List<String> added = new ArrayList<>();
        List<String> skipped = new ArrayList<>();
        if (models != null) {
            for (String rawModel : models) {
                String model = normalizeModel(rawModel, id);
                if (model.isEmpty()) {
                    continue;
                }
                String providerId = id + "/" + model;
                if (existing.contains(providerId)) {
                    skipped.add(model);
                    continue;
                }
                Map<String, Object> create = new LinkedHashMap<>();
                create.put("sourceId", id);
                create.put("model", model);
                create.put("enable", true);
                // 不声明模态时 AstrBot 视为「只能文本」，带图请求会回退到别的来源
                // （2026-12-08 实测：Go 模型缺 modalities → 回退到 key 已失效的 deepseek → 401）
                create.put("modalities", List.of("text", "tool_use"));
                createProvider(create);
                existing.add(providerId);
                added.add(model);
                if (added.size() >= 50) {
                    break;   // 防止一次把几百个模型灌进去
                }
            }
        }
        result.put("modelsAdded", added);
        result.put("modelsSkipped", skipped);
        result.put("modelsTotal", existing.size());
        return result;
    }

    /** 提供商 id 归一化：AstrBot 的 provider id 参与 URL（`/providers/<id>/enabled`），必须可寻址。 */
    static String normalizeSourceId(String raw) {
        if (raw == null || raw.isBlank()) {
            return "";
        }
        String id = raw.trim().toLowerCase().replaceAll("[^a-z0-9._-]+", "-");
        id = id.replaceAll("^-+", "").replaceAll("-+$", "");
        return id.length() > 40 ? id.substring(0, 40) : id;
    }

    private static String normalizeModel(String rawModel, String sourceId) {
        if (rawModel == null) {
            return "";
        }
        String model = rawModel.trim();
        if (model.startsWith(sourceId + "/")) {
            model = model.substring(sourceId.length() + 1);
        }
        return model.length() > 120 ? "" : model;
    }

    /** 出站地址校验：只允许公网 http/https，挡掉回环/内网（与「从提供商拉模型」同口径）。 */
    private static void assertPublicHttpUrl(String url) {
        java.net.URI uri;
        try {
            uri = java.net.URI.create(url.trim());
        }
        catch (Exception e) {
            throw new BizException(400, "Base URL 不是合法 URL");
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase();
        if (!scheme.equals("http") && !scheme.equals("https")) {
            throw new BizException(400, "Base URL 只允许 http/https");
        }
        String host = uri.getHost();
        if (host == null || host.isBlank()) {
            throw new BizException(400, "Base URL 缺少主机名");
        }
        // 本机模型（Ollama / LM Studio / vLLM）是常见用法：AstrBot 就跑在本机，
        // 回环地址不是 SSRF，放行；内网段与链路本地（含 169.254.169.254 元数据）仍然拦。
        boolean loopbackHost = host.equalsIgnoreCase("localhost")
                || host.equalsIgnoreCase("127.0.0.1")
                || host.equalsIgnoreCase("::1")
                || host.equalsIgnoreCase("[::1]");
        try {
            for (java.net.InetAddress addr : java.net.InetAddress.getAllByName(host)) {
                if (addr.isAnyLocalAddress() || addr.isLinkLocalAddress()) {
                    throw new BizException(400, "Base URL 不允许指向链路本地/通配地址");
                }
                if (!loopbackHost && (addr.isLoopbackAddress() || addr.isSiteLocalAddress())) {
                    throw new BizException(400, "Base URL 不允许指向内网/回环地址");
                }
            }
        }
        catch (java.net.UnknownHostException e) {
            throw new BizException(400, "Base URL 主机名无法解析");
        }
    }

    /** 删除模型 */
    public void deleteProvider(String id) {
        if (id == null || id.isBlank()) throw new BizException(400, "模型 ID 不能为空");
        call(HttpMethod.DELETE, "/api/v1/providers/by-id?provider_id=" + encode(id), null);
    }

    // ======================================================================
    // 写：配置档案
    // ======================================================================

    /**
     * 把全局 provider_sources + provider[] 同步进每份配置档案（先 dry-run 再 apply）。
     *
     * <p>4.28 的档案是整份配置快照：旧档案里可能只有 SiliconFlow 或根本没有 provider[]，
     * 一旦某人删掉旧 key 就会在档案驱动路径上报 401。同步后档案与全局一致；
     * 可选把每份档案的主模型统一改成某个模型（例如 {@code deepseek/deepseek-flash}）。</p>
     *
     * @param apply        false = 只返回将发生的变化，不写
     * @param mainModelId  可选：统一改写档案主模型；blank = 保持原样
     */
    public Map<String, Object> syncProfiles(boolean apply, String mainModelId) {
        JsonNode sources = listProviderSources();
        JsonNode providers = listProviders();
        JsonNode profiles = listConfigProfiles();
        String targetModel = mainModelId == null ? "" : mainModelId.trim();

        List<Map<String, Object>> items = new ArrayList<>();
        int changed = 0;
        for (JsonNode profile : profiles) {
            String id = profile.path("id").asText();
            String name = profile.path("name").asText();
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", id);
            item.put("name", name);
            try {
                JsonNode data = call(HttpMethod.GET, "/api/v1/config-profiles/" + encode(id), null).path("data");
                JsonNode configNode = data.path("config");
                if (!configNode.isObject()) {
                    item.put("skipped", "档案配置不可读");
                    items.add(item);
                    continue;
                }
                ObjectNode config = (ObjectNode) configNode.deepCopy();
                String beforeMain = config.path("agent_runner").path("config").path("model").path("provider_id").asText("");
                int beforeProviders = config.path("provider").size();
                int beforeSources = config.path("provider_sources").size();

                config.set("provider_sources", sources.deepCopy());
                config.set("provider", providers.deepCopy());
                String afterMain = beforeMain;
                if (!targetModel.isEmpty()) {
                    ObjectNode agentRunner = config.with("agent_runner");
                    ObjectNode agentConfig = agentRunner.with("config");
                    agentConfig.with("model").put("provider_id", targetModel);
                    afterMain = targetModel;
                }
                boolean dirty = beforeProviders != providers.size()
                        || beforeSources != sources.size()
                        || !beforeMain.equals(afterMain);
                item.put("mainModelBefore", beforeMain);
                item.put("mainModelAfter", afterMain);
                item.put("providerCountBefore", beforeProviders);
                item.put("providerCountAfter", providers.size());
                item.put("sourceCountBefore", beforeSources);
                item.put("sourceCountAfter", sources.size());
                item.put("changed", dirty);
                if (dirty) changed++;
                if (apply && dirty) {
                    call(HttpMethod.PUT, "/api/v1/config-profiles/" + encode(id), config);
                    item.put("applied", true);
                }
                items.add(item);
            } catch (Exception e) {
                item.put("error", e.getMessage());
                items.add(item);
            }
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("applied", apply);
        result.put("changedCount", changed);
        result.put("items", items);
        return result;
    }

    /** 删除配置档案（系统底座档案先挡住） */
    public void deleteProfile(String id) {
        if (id == null || id.isBlank()) throw new BizException(400, "档案 ID 不能为空");
        JsonNode profiles = listConfigProfiles();
        String name = null;
        for (JsonNode profile : profiles) {
            if (id.equals(profile.path("id").asText())) {
                name = profile.path("name").asText();
                break;
            }
        }
        if (name == null) throw new BizException(404, "档案不存在：" + id);
        Set<String> protectedNames = Set.of(
                visionConfigName == null ? "vision" : visionConfigName.trim(),
                visionTaskConfigName == null ? "vision-task" : visionTaskConfigName.trim(),
                personaTextBaseProfile == null ? "ray" : personaTextBaseProfile.trim());
        if (protectedNames.contains(name)) {
            throw new BizException(400, "「" + name + "」是系统底座档案（人格/视觉链路在用），不能删除");
        }
        call(HttpMethod.DELETE, "/api/v1/config-profiles/" + encode(id), null);
    }

    // ======================================================================
    // 内部：HTTP 调用与映射
    // ======================================================================

    private JsonNode call(HttpMethod method, String path, Object body) {
        try {
            HttpHeaders headers = new HttpHeaders();
            headers.set("X-API-Key", astrBotToken);
            headers.setContentType(MediaType.APPLICATION_JSON);
            headers.setAccept(List.of(MediaType.APPLICATION_JSON));
            // 用 URI 而不是拼接后的 String：String 形式会被 RestTemplate 再编码一次，
            // 查询参数里的 %2F 会变成 %252F，AstrBot 收到不存在的 id 却仍回 "删除成功"（静默不删）。
            java.net.URI uri = java.net.URI.create(astrBotApiUrl + path);
            ResponseEntity<String> response = restTemplate.exchange(
                    uri, method, new HttpEntity<>(body, headers), String.class);
            String text = response.getBody();
            JsonNode root = text == null || text.isBlank() ? objectMapper.createObjectNode()
                    : objectMapper.readTree(text);
            if (root.has("status") && !"ok".equals(root.path("status").asText())) {
                throw new BizException(502, "AstrBot 返回失败：" + root.path("message").asText("未知错误"));
            }
            return root;
        } catch (BizException e) {
            throw e;
        } catch (HttpStatusCodeException e) {
            String detail = e.getResponseBodyAsString();
            try {
                JsonNode err = objectMapper.readTree(detail);
                detail = err.path("message").asText(err.path("detail").asText(detail));
            } catch (Exception ignored) {
                // 保留原始响应体
            }
            throw new BizException(502, "AstrBot 接口失败（HTTP " + e.getStatusCode().value() + "）：" + detail);
        } catch (Exception e) {
            throw new BizException(502, "AstrBot 接口不可用：" + e.getMessage());
        }
    }

    private JsonNode listProviderSources() {
        return call(HttpMethod.GET, "/api/v1/provider-sources", null).path("data").path("provider_sources");
    }

    private JsonNode listProviders() {
        return call(HttpMethod.GET, "/api/v1/providers", null).path("data").path("providers");
    }

    private JsonNode listConfigProfiles() {
        return call(HttpMethod.GET, "/api/v1/config-profiles", null).path("data").path("info_list");
    }

    private JsonNode fetchProviderSource(String id) {
        JsonNode data = call(HttpMethod.GET, "/api/v1/provider-sources/by-id?source_id=" + encode(id), null).path("data");
        // AstrBot 返回 {"provider_source": {...}}：取内层，否则 updateSource 会把整个包装对象当配置回写，
        // 结果 provider_sources 里出现嵌套的 provider_source 字段（实测 PUT 直接 500、记录被写坏）。
        JsonNode source = data.path("provider_source");
        if (source.isObject()) {
            return source;
        }
        if (!data.isObject()) throw new BizException(404, "提供商不存在：" + id);
        return data;
    }

    private List<Map<String, Object>> mapSources(JsonNode sources, JsonNode providers) {
        List<Map<String, Object>> list = new ArrayList<>();
        for (JsonNode source : sources) {
            Map<String, Object> item = new LinkedHashMap<>();
            String id = source.path("id").asText();
            item.put("id", id);
            item.put("type", source.path("type").asText(""));
            item.put("apiBase", source.path("api_base").asText(""));
            item.put("enable", source.path("enable").asBoolean(true));
            item.put("timeout", source.path("timeout").asInt(120));
            String rawKey = firstKey(source.path("key"));
            item.put("keySet", !rawKey.isBlank());
            item.put("keyMasked", maskKey(rawKey));
            int count = 0;
            for (JsonNode provider : providers) {
                if (id.equals(providerSourceId(provider))) count++;
            }
            item.put("providerCount", count);
            list.add(item);
        }
        return list;
    }

    private List<Map<String, Object>> mapProviders(JsonNode providers, JsonNode sources) {
        Map<String, String> maskedBySource = new LinkedHashMap<>();
        for (JsonNode source : sources) {
            maskedBySource.put(source.path("id").asText(), maskKey(firstKey(source.path("key"))));
        }
        List<Map<String, Object>> list = new ArrayList<>();
        for (JsonNode provider : providers) {
            String sourceId = providerSourceId(provider);
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", provider.path("id").asText());
            item.put("sourceId", sourceId);
            item.put("model", provider.path("model").asText(""));
            item.put("enable", provider.path("enable").asBoolean(true));
            item.put("modalities", textList(provider.path("modalities")));
            item.put("maxContextTokens", provider.path("max_context_tokens").asLong(0));
            String directKey = firstKey(provider.path("key"));
            item.put("keyMasked", directKey.isBlank() ? maskedBySource.getOrDefault(sourceId, "") : maskKey(directKey));
            list.add(item);
        }
        return list;
    }

    private List<Map<String, Object>> mapProfiles(JsonNode profiles) {
        List<Map<String, Object>> list = new ArrayList<>();
        for (JsonNode profile : profiles) {
            String id = profile.path("id").asText();
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", id);
            item.put("name", profile.path("name").asText(""));
            try {
                JsonNode config = call(HttpMethod.GET, "/api/v1/config-profiles/" + encode(id), null)
                        .path("data").path("config");
                item.put("mainModelId", config.path("agent_runner").path("config").path("model").path("provider_id").asText(""));
                item.put("providerCount", config.path("provider").size());
                item.put("sourceCount", config.path("provider_sources").size());
                item.put("personaId", config.path("agent_runner").path("config").path("persona").path("persona_id").asText(""));
            } catch (Exception e) {
                item.put("error", e.getMessage());
            }
            list.add(item);
        }
        return list;
    }

    private static List<String> textList(JsonNode node) {
        List<String> list = new ArrayList<>();
        if (node != null && node.isArray()) {
            for (JsonNode item : node) list.add(item.asText());
        }
        return list;
    }

    /**
     * 模型归属的提供商 id：优先 provider_source_id；旧/手工创建的条目可能没有这个字段，
     * 此时用模型 id 的第一段（AstrBot 的 id 约定就是 {@code sourceId/model}）。
     */
    private static String providerSourceId(JsonNode provider) {
        String declared = provider.path("provider_source_id").asText("");
        if (!declared.isBlank()) return declared;
        String id = provider.path("id").asText("");
        int slash = id.indexOf('/');
        return slash > 0 ? id.substring(0, slash) : "";
    }

    private static String firstKey(JsonNode keyNode) {
        if (keyNode == null) return "";
        if (keyNode.isArray()) {
            for (JsonNode item : keyNode) {
                String value = item.asText("");
                if (!value.isBlank()) return value;
            }
            return "";
        }
        return keyNode.asText("");
    }

    /** 密钥缩写：只露前 6 位与后 4 位，中间用省略号；太短则整体打码 */
    public static String maskKey(String key) {
        if (key == null || key.isBlank()) return "";
        String value = key.trim();
        if (value.length() <= 10) return "****";
        return value.substring(0, 6) + "…" + value.substring(value.length() - 4);
    }

    private static String text(Object value) {
        return value == null ? "" : String.valueOf(value).trim();
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    private static String encodePath(String value) {
        return value.replace(" ", "%20");
    }
}
