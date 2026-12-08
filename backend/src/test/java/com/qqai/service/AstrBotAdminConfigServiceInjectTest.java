package com.qqai.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.qqai.exception.BizException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;
import org.springframework.web.client.RestTemplate;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * 面板里的提供商必须真正写进 AstrBot。
 * 用户 2026-12-08 反馈「新增 opencode 后 AstrBot 里没有」：根因是只存了 user_settings，
 * 从没调用 /api/v1/provider-sources 与 /api/v1/providers。
 */
class AstrBotAdminConfigServiceInjectTest {

    private RestTemplate restTemplate;
    private AstrBotAdminConfigService service;
    private final List<Map<String, Object>> calls = new ArrayList<>();
    private boolean sourceExists;
    private boolean modelExists;

    @BeforeEach
    void setUp() throws Exception {
        restTemplate = mock(RestTemplate.class);
        service = new AstrBotAdminConfigService(restTemplate, new ObjectMapper(),
                mock(ConfigService.class), mock(Environment.class));
        set("astrBotApiUrl", "http://127.0.0.1:6185");
        set("astrBotToken", "abk_test");
        stubRestTemplate();
    }

    private void stubRestTemplate() {
        when(restTemplate.exchange(any(URI.class), any(HttpMethod.class), any(HttpEntity.class), eq(String.class)))
                .thenAnswer(invocation -> {
                    URI uri = invocation.getArgument(0);
                    HttpMethod method = invocation.getArgument(1);
                    @SuppressWarnings("unchecked")
                    HttpEntity<Map<String, Object>> entity = invocation.getArgument(2);
                    String path = uri.getPath();
                    Map<String, Object> body = entity.getBody() == null ? Map.of() : entity.getBody();
                    calls.add(Map.of("method", method.name(), "path", path, "body", body));
                    return ResponseEntity.ok(responseFor(method, path));
                });
    }

    @Test
    void createsSourceAndModelsWhenMissing() {
        sourceExists = false;
        modelExists = false;

        Map<String, Object> result = service.injectProvider("OpenCode",
                "https://opencode.ai/inference/openai/v1", "sk-real-key",
                List.of("qwen3-coder", "gpt-4o-mini"));

        assertEquals("opencode", result.get("id"));
        assertEquals("created", result.get("sourceAction"));
        assertEquals(List.of("qwen3-coder", "gpt-4o-mini"), result.get("modelsAdded"));

        Map<String, Object> sourcePost = bodyOf(find("POST", "/api/v1/provider-sources"));
        assertNotNull(sourcePost, "必须向 AstrBot 新建 provider-source");
        assertEquals("opencode", sourcePost.get("id"));
        assertEquals("https://opencode.ai/inference/openai/v1", sourcePost.get("api_base"));
        assertEquals(List.of("sk-real-key"), sourcePost.get("key"));

        List<Map<String, Object>> providerPosts = bodiesOf("POST", "/api/v1/providers");
        assertEquals(2, providerPosts.size());
        assertEquals("opencode", providerPosts.get(0).get("provider_source_id"));
        assertEquals("opencode/qwen3-coder", providerPosts.get(0).get("id"));
        assertEquals(List.of("text", "tool_use"), providerPosts.get(0).get("modalities"),
                "新建模型必须声明模态，否则带图请求会回退到别的来源");
    }

    @Test
    void updatesExistingSourceKeepingRealKeyWhenMaskedAndSkipsExistingModel() {
        sourceExists = true;
        modelExists = true;

        Map<String, Object> result = service.injectProvider("opencode",
                "https://opencode.ai/inference/openai/v1", "sk-o****1234", List.of("qwen3-coder"));

        assertEquals("updated(base only, key kept)", result.get("sourceAction"));
        assertEquals(List.of("qwen3-coder"), result.get("modelsSkipped"));

        Map<String, Object> put = bodyOf(find("PUT", "/api/v1/provider-sources/by-id"));
        assertNotNull(put, "已存在时必须走 by-id 更新");
        assertEquals("https://opencode.ai/inference/openai/v1", put.get("api_base"));
        assertEquals(List.of("sk-old-key"), put.get("key"), "掩码不能覆盖真实 key");
        assertFalse(put.containsKey("provider_source"), "不能把 by-id 的包装对象回写（会写坏记录并让 AstrBot 500）");
        assertTrue(bodiesOf("POST", "/api/v1/providers").isEmpty(), "已存在的模型不再重复创建");
    }

    @Test
    void rejectsMaskedKeyWhenSourceMissing() {
        sourceExists = false;

        BizException e = assertThrows(BizException.class, () -> service.injectProvider(
                "newone", "https://8.8.8.8/v1", "sk-n****5678", List.of()));

        assertTrue(e.getMessage().contains("完整"), e.getMessage());
    }

    @Test
    void rejectsPrivateAndNonHttpBaseUrlButAllowsLoopback() {
        // 本机模型（Ollama 等）合法：AstrBot 就在本机，回环不是 SSRF
        sourceExists = false;
        service.injectProvider("ollama", "http://127.0.0.1:11434/v1", "sk-local", List.of());
        Map<String, Object> created = bodyOf(find("POST", "/api/v1/provider-sources"));
        assertNotNull(created, "本机 Base URL 应被接受");
        assertEquals("http://127.0.0.1:11434/v1", created.get("api_base"));

        assertThrows(BizException.class,
                () -> service.injectProvider("x", "http://10.0.0.8/v1", "sk-k", List.of()));
        assertThrows(BizException.class,
                () -> service.injectProvider("x", "http://169.254.169.254/latest", "sk-k", List.of()));
        assertThrows(BizException.class,
                () -> service.injectProvider("x", "file:///etc/passwd", "sk-k", List.of()));
    }

    @Test
    void normalizesIds() {
        assertEquals("opencode", AstrBotAdminConfigService.normalizeSourceId("OpenCode"));
        assertEquals("my-vendor-2", AstrBotAdminConfigService.normalizeSourceId("  My Vendor 2  "));
        assertEquals("opencode.ai", AstrBotAdminConfigService.normalizeSourceId("opencode.ai/"));
        assertEquals("", AstrBotAdminConfigService.normalizeSourceId("   "));
    }

    /**
     * OpenCode Go 端点不带 x-opencode-session 会直接 400
     * （"Request is missing x-opencode-session and cannot be routed efficiently"），
     * 所以只要 Base URL 指向 opencode.ai/inference/go 就必须补头；别的来源不能乱加。
     */
    @Test
    void opencodeGoSourceGetsSessionHeader() {
        sourceExists = false;
        modelExists = false;

        service.injectProvider("opencodego", "https://opencode.ai/inference/go/v1", "sk-go-key", List.of());

        Map<String, Object> sourcePost = bodyOf(find("POST", "/api/v1/provider-sources"));
        assertNotNull(sourcePost);
        Object headers = sourcePost.get("custom_headers");
        assertTrue(headers instanceof Map<?, ?>, "Go 来源必须带 custom_headers");
        Map<?, ?> headerMap = (Map<?, ?>) headers;
        assertEquals("qqai-astrbot", headerMap.get("x-opencode-session"));
        assertEquals("qqai-astrbot/1.0", headerMap.get("User-Agent"));

        // 普通来源不应被塞头
        sourceExists = false;
        calls.clear();
        service.injectProvider("plain", "https://8.8.8.8/v1", "sk-plain", List.of());
        Map<String, Object> plainPost = bodyOf(find("POST", "/api/v1/provider-sources"));
        assertNotNull(plainPost);
        assertFalse(plainPost.containsKey("custom_headers"));
    }

    // ---------- helpers ----------

    private String responseFor(HttpMethod method, String path) {
        if (method == HttpMethod.GET && path.equals("/api/v1/provider-sources")) {
            return sourceExists
                    ? "{\"data\":{\"provider_sources\":[{\"id\":\"opencode\",\"api_base\":\"https://old\","
                      + "\"key\":[\"sk-old-key\"],\"enable\":true,\"timeout\":120}]}}"
                    : "{\"data\":{\"provider_sources\":[]}}";
        }
        if (method == HttpMethod.GET && path.equals("/api/v1/provider-sources/by-id")) {
            return "{\"data\":{\"id\":\"opencode\",\"api_base\":\"https://old\",\"key\":[\"sk-old-key\"],"
                    + "\"enable\":true,\"timeout\":120}}";
        }
        if (method == HttpMethod.GET && path.equals("/api/v1/providers")) {
            return modelExists
                    ? "{\"data\":{\"providers\":[{\"id\":\"opencode/qwen3-coder\","
                      + "\"provider_source_id\":\"opencode\"}]}}"
                    : "{\"data\":{\"providers\":[]}}";
        }
        return "{\"status\":\"ok\"}";
    }

    private Map<String, Object> find(String method, String path) {
        return calls.stream()
                .filter(c -> method.equals(c.get("method")) && path.equals(c.get("path")))
                .findFirst().orElse(null);
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> bodyOf(Map<String, Object> call) {
        return call == null ? null : (Map<String, Object>) call.get("body");
    }

    private List<Map<String, Object>> bodiesOf(String method, String path) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> c : findAll(method, path)) {
            out.add(bodyOf(c));
        }
        return out;
    }

    private List<Map<String, Object>> findAll(String method, String path) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> c : calls) {
            if (method.equals(c.get("method")) && path.equals(c.get("path"))) {
                out.add(c);
            }
        }
        return out;
    }

    private void set(String field, Object value) throws Exception {
        java.lang.reflect.Field f = AstrBotAdminConfigService.class.getDeclaredField(field);
        f.setAccessible(true);
        f.set(service, value);
    }
}
