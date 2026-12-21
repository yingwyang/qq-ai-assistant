package com.qqai.kb;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestTemplate;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 本地 embedding sidecar 客户端（OpenAI 兼容 /v1/embeddings）。
 */
@Service
public class KbEmbeddingClient {

    private static final int MAX_BATCH = 32;

    private final KbProperties properties;
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final RestTemplate restTemplate;
    private final RestTemplate warmupRestTemplate;

    public KbEmbeddingClient(KbProperties properties) {
        this.properties = properties;
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Math.min(properties.getEmbedding().getTimeoutMs(), 2000));
        factory.setReadTimeout(Math.max(properties.getEmbedding().getTimeoutMs(), 500));
        this.restTemplate = new RestTemplate(factory);
        SimpleClientHttpRequestFactory warmupFactory = new SimpleClientHttpRequestFactory();
        warmupFactory.setConnectTimeout(Math.min(properties.getEmbedding().getTimeoutMs(), 2000));
        warmupFactory.setReadTimeout(Math.max(properties.getEmbedding().getWarmupTimeoutMs(), 1000));
        this.warmupRestTemplate = new RestTemplate(warmupFactory);
    }

    public List<float[]> embed(List<String> texts) {
        if (texts == null || texts.isEmpty()) {
            return List.of();
        }
        List<float[]> all = new ArrayList<>(texts.size());
        for (int start = 0; start < texts.size(); start += MAX_BATCH) {
            List<String> batch = texts.subList(start, Math.min(texts.size(), start + MAX_BATCH));
            all.addAll(embedBatch(restTemplate, batch));
        }
        return all;
    }

    public float[] embedOne(String text) {
        List<float[]> vectors = embed(List.of(text));
        if (vectors.isEmpty()) {
            throw new IllegalStateException("embedding 服务返回空结果");
        }
        return vectors.get(0);
    }

    /** 使用长读超时触发模型首次加载；仅用于启动预热，不参与普通查询延迟预算。 */
    public void warmup() {
        List<float[]> vectors = embedBatch(warmupRestTemplate, List.of("向量模型启动预热"));
        if (vectors.isEmpty()) {
            throw new IllegalStateException("embedding 预热返回空结果");
        }
    }

    private List<float[]> embedBatch(RestTemplate client, List<String> batch) {
        String base = properties.getEmbedding().getBaseUrl();
        if (base == null || base.isBlank()) {
            throw new IllegalStateException("kb.embedding.base-url 未配置");
        }
        String url = base.replaceAll("/+$", "") + "/embeddings";
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("input", batch);
        body.put("model", properties.getEmbedding().getModel());

        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        String raw = client.postForObject(url, new HttpEntity<>(body, headers), String.class);
        try {
            JsonNode root = objectMapper.readTree(raw);
            JsonNode data = root.path("data");
            if (!data.isArray() || data.size() != batch.size()) {
                throw new IllegalStateException("embedding 返回条数不匹配: " + data.size());
            }
            List<float[]> vectors = new ArrayList<>(data.size());
            for (JsonNode item : data) {
                JsonNode embedding = item.path("embedding");
                float[] vector = new float[embedding.size()];
                for (int i = 0; i < vector.length; i++) {
                    vector[i] = (float) embedding.get(i).asDouble();
                }
                if (vector.length != properties.getEmbedding().getDim()) {
                    throw new IllegalStateException("embedding 维度不符: 期望 "
                            + properties.getEmbedding().getDim() + "，实际 " + vector.length);
                }
                vectors.add(vector);
            }
            return vectors;
        } catch (IllegalStateException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("解析 embedding 响应失败: " + e.getMessage(), e);
        }
    }
}
