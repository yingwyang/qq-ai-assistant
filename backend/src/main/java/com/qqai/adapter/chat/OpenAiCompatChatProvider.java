package com.qqai.adapter.chat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.qqai.capability.HealthStatus;
import com.qqai.capability.chat.ChatProvider;
import com.qqai.capability.chat.ChatReply;
import com.qqai.capability.chat.ChatRequest;
import com.qqai.exception.BizException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestTemplate;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * OpenAI 兼容通道（兜底用）。
 *
 * <p>只在 AstrBot 不可达时由 {@link FallbackChatProvider} 调用：直接打
 * {@code {base-url}/chat/completions}，不经过 AstrBot，因此不提供会话记忆、人格、
 * 视觉档案与工具循环；这也是它只做「能答话」而不是替代 AstrBot 的原因。</p>
 *
 * <p>{@code ai.fallback.enabled=false}（默认）时本类不发任何请求——没有配 key 的部署
 * 不应该因为多了个兜底而出现「悄悄换模型」。{@link #isAvailable()} 为 false 时调用方
 * 应直接抛出原始异常。</p>
 */
@Service
public class OpenAiCompatChatProvider implements ChatProvider {

    private static final Logger log = LoggerFactory.getLogger(OpenAiCompatChatProvider.class);

    private final ObjectMapper objectMapper;
    private final RestTemplate restTemplate;

    @Value("${ai.fallback.enabled:false}")
    private boolean enabled;

    @Value("${ai.fallback.base-url:}")
    private String baseUrl;

    @Value("${ai.fallback.api-key:}")
    private String apiKey;

    @Value("${ai.fallback.model:}")
    private String model;

    @Value("${ai.fallback.system-prompt:}")
    private String systemPrompt;

    public OpenAiCompatChatProvider(ObjectMapper objectMapper) {
        this(objectMapper, 60000);
    }

    @org.springframework.beans.factory.annotation.Autowired
    public OpenAiCompatChatProvider(ObjectMapper objectMapper,
                                    @Value("${ai.fallback.timeout-ms:60000}") int timeoutMs) {
        this.objectMapper = objectMapper;
        int timeout = timeoutMs > 0 ? timeoutMs : 60000;
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Math.min(5000, timeout));
        factory.setReadTimeout(timeout);
        this.restTemplate = new RestTemplate(factory);
        this.restTemplate.getMessageConverters().add(new MappingJackson2HttpMessageConverter(objectMapper));
    }

    /** 配置齐全才可用：enabled + base-url + model（key 可为空，兼容本地 vLLM/Ollama）。 */
    public boolean isAvailable() {
        return enabled && hasText(baseUrl) && hasText(model);
    }

    public String describe() {
        return isAvailable() ? (model + " @ " + baseUrl) : "未配置";
    }

    @Override
    public ChatReply chat(ChatRequest request) {
        if (!isAvailable()) {
            throw new BizException(503, "AI_FALLBACK_DISABLED", "未配置兜底模型");
        }
        if (request.hasImage()) {
            // 兜底通道不处理图片：图片要 base64/multimodal 组装，且没有视觉档案，贸然发过去只会得到错误回答
            throw new BizException(503, "AI_FALLBACK_TEXT_ONLY", "兜底通道仅支持文本，带图请求需要 AstrBot 的视觉档案");
        }

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", model.trim());
        List<Map<String, String>> messages = new ArrayList<>();
        if (hasText(systemPrompt)) {
            messages.add(message("system", systemPrompt.trim()));
        }
        messages.add(message("user", request.text() == null ? "" : request.text()));
        body.put("messages", messages);
        body.put("stream", false);

        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.set("Accept", "application/json");
        if (hasText(apiKey)) {
            headers.setBearerAuth(apiKey.trim());
        }

        long started = System.currentTimeMillis();
        String raw;
        try {
            raw = restTemplate.postForObject(endpoint(), new HttpEntity<>(body, headers), String.class);
        }
        catch (org.springframework.web.client.HttpStatusCodeException e) {
            int status = e.getStatusCode().value();
            log.warn("兜底模型调用失败 model={} status={}", model, status);
            if (status == 429 || status == 402) {
                throw new BizException(429, "AI_FALLBACK_LIMIT", "备用模型额度不足或请求受限，请稍后重试");
            }
            throw new BizException(503, "AI_FALLBACK_FAILED", "备用模型调用失败，请检查提供商配置");
        }
        catch (org.springframework.web.client.RestClientException e) {
            log.warn("兜底模型调用失败 model={} 耗时 {}ms 类型={}",
                    model, System.currentTimeMillis() - started, e.getClass().getSimpleName());
            if (e.getMostSpecificCause() instanceof java.net.SocketTimeoutException) {
                throw new BizException(504, "AI_FALLBACK_TIMEOUT", "备用模型响应超时，请稍后重试");
            }
            throw new BizException(503, "AI_FALLBACK_FAILED", "备用模型暂不可用，请稍后重试");
        }

        ChatReply reply = parse(raw);
        log.info("兜底模型已应答 model={} 耗时 {}ms tokens={}",
                model, System.currentTimeMillis() - started, reply.totalTokens());
        return reply;
    }

    String endpoint() {
        String base = baseUrl.trim();
        while (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        return base + "/chat/completions";
    }

    /** 解析 OpenAI 兼容响应；解析不出正文就报错，避免把空串当成回答。 */
    ChatReply parse(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new BizException(503, "AI_FALLBACK_EMPTY", "兜底模型返回空响应");
        }
        try {
            JsonNode root = objectMapper.readTree(raw);
            JsonNode choices = root.path("choices");
            if (!choices.isArray() || choices.isEmpty()) {
                throw new BizException(503, "AI_FALLBACK_EMPTY", "兜底模型响应缺少 choices");
            }
            String content = choices.get(0).path("message").path("content").asText("");
            if (content.isBlank()) {
                throw new BizException(503, "AI_FALLBACK_EMPTY", "兜底模型返回了空内容");
            }
            JsonNode usage = root.path("usage");
            Integer prompt = usage.has("prompt_tokens") ? usage.get("prompt_tokens").asInt() : null;
            Integer completion = usage.has("completion_tokens") ? usage.get("completion_tokens").asInt() : null;
            Integer total = usage.has("total_tokens") ? usage.get("total_tokens").asInt() : null;
            return new ChatReply(content.trim(), prompt, completion, total);
        }
        catch (BizException e) {
            throw e;
        }
        catch (Exception e) {
            throw new BizException(503, "AI_FALLBACK_BAD_JSON", "兜底模型响应无法解析：" + e.getClass().getSimpleName());
        }
    }

    @Override
    public HealthStatus health() {
        if (!isAvailable()) {
            return new HealthStatus(false, "兜底通道未启用");
        }
        return new HealthStatus(true, "兜底通道已配置：" + describe());
    }

    private static Map<String, String> message(String role, String content) {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("role", role);
        m.put("content", content);
        return m;
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }
}
