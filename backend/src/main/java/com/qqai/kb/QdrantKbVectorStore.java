package com.qqai.kb;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.qqai.entity.Message;
import com.qqai.entity.MessageEmbedding;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.client.ResourceAccessException;

import java.time.Duration;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;

/** Qdrant REST 查询实现；服务端直接完成 group/self_qq/model_version 过滤。 */
@Service
public class QdrantKbVectorStore implements KbVectorStore {

    private static final ZoneId SHANGHAI = ZoneId.of("Asia/Shanghai");

    private final KbProperties properties;
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final RestClient restClient;

    public QdrantKbVectorStore(KbProperties properties) {
        this.properties = properties;
        KbProperties.Qdrant qdrant = properties.getQdrant();
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        int timeout = Math.max(100, qdrant.getTimeoutMs());
        factory.setConnectTimeout(Duration.ofMillis(Math.min(timeout, 1000)));
        factory.setReadTimeout(Duration.ofMillis(timeout));
        RestClient.Builder builder = RestClient.builder()
                .baseUrl(qdrant.getUrl())
                .requestFactory(factory);
        if (qdrant.getApiKey() != null && !qdrant.getApiKey().isBlank()) {
            builder.defaultHeader("api-key", qdrant.getApiKey());
        }
        this.restClient = builder.build();
    }

    @Override
    public String name() {
        return "qdrant";
    }

    public void upsertMessage(Message message, List<MessageEmbedding> rows, List<float[]> vectors) {
        if (!writeRequired()) return;
        if (message == null || rows == null || rows.isEmpty()) return;
        if (vectors == null || vectors.size() != rows.size()) {
            throw new IllegalArgumentException("Qdrant 向量数量与切片数量不一致");
        }
        try {
            ObjectNode body = objectMapper.createObjectNode();
            ArrayNode points = body.putArray("points");
            for (int i = 0; i < rows.size(); i++) {
                MessageEmbedding row = rows.get(i);
                float[] values = vectors.get(i);
                ObjectNode point = points.addObject();
                point.put("id", QdrantPointIds.forChunk(row.getMessageId(), row.getChunkIndex()));
                ArrayNode vector = point.putArray("vector");
                for (float value : values) vector.add(value);
                ObjectNode payload = point.putObject("payload");
                payload.put("embedding_id", row.getId());
                payload.put("message_db_id", row.getMessageId());
                payload.put("platform_message_id", message.getMessageId() == null ? "" : message.getMessageId());
                payload.put("group_id", row.getGroupId());
                payload.put("self_qq", message.getSelfQq() == null ? "" : message.getSelfQq());
                payload.put("chunk_index", row.getChunkIndex());
                payload.put("chunk_text", row.getChunkText());
                payload.put("content_hash", row.getContentHash());
                payload.put("model", row.getModel());
                payload.put("model_version", properties.getQdrant().getModelVersion());
                payload.put("send_time_epoch", message.getSendTime() == null ? 0
                        : message.getSendTime().atZone(SHANGHAI).toEpochSecond());
            }
            executeWrite(() -> restClient.put()
                        .uri("/collections/{collection}/points?wait=true", properties.getQdrant().getCollection())
                        .contentType(MediaType.APPLICATION_JSON)
                        .body(body)
                        .retrieve()
                        .toBodilessEntity());
        } catch (Exception e) {
            throw new IllegalStateException("Qdrant 写入失败: " + errorText(e), e);
        }
    }

    public void deleteByMessageId(Long messageId) {
        if (!writeRequired()) return;
        if (messageId == null) return;
        deleteByFilter(keyword("message_db_id", messageId));
    }

    public void deleteByGroup(String groupId) {
        if (!writeRequired()) return;
        if (groupId == null || groupId.isBlank()) return;
        deleteByFilter(keyword("group_id", groupId));
    }

    public boolean available() {
        KbProperties.Qdrant q = properties.getQdrant();
        return q.isEnabled() && q.getApiKey() != null && !q.getApiKey().isBlank()
                && q.getUrl() != null && !q.getUrl().isBlank()
                && q.getCollection() != null && !q.getCollection().isBlank();
    }

    public long pointCount() {
        if (!available()) return -1;
        JsonNode response = restClient.get()
                .uri("/collections/{collection}", properties.getQdrant().getCollection())
                .retrieve()
                .body(JsonNode.class);
        return response == null ? -1 : response.path("result").path("points_count").asLong(-1);
    }

    @Override
    public List<KbVectorHit> search(String groupId, String selfQq, float[] queryVector,
                                    int limit, double minScore) {
        if (!available() || groupId == null || groupId.isBlank() || selfQq == null
                || queryVector == null || queryVector.length == 0) {
            return List.of();
        }
        try {
            ObjectNode body = objectMapper.createObjectNode();
            ArrayNode vector = body.putArray("query");
            for (float value : queryVector) vector.add(value);
            body.put("limit", Math.max(1, limit));
            body.put("with_payload", true);
            body.put("with_vector", false);
            body.put("score_threshold", minScore);
            body.set("filter", filter(groupId, selfQq, properties.getQdrant().getModelVersion()));

            JsonNode response = restClient.post()
                    .uri("/collections/{collection}/points/query", properties.getQdrant().getCollection())
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(body)
                    .retrieve()
                    .body(JsonNode.class);
            JsonNode result = response == null ? null : response.path("result");
            JsonNode points = result == null ? null : result.path("points");
            if (points == null || !points.isArray()) return List.of();

            List<KbVectorHit> hits = new ArrayList<>();
            for (JsonNode point : points) {
                JsonNode payload = point.path("payload");
                long messageId = payload.path("message_db_id").asLong(0);
                if (messageId <= 0) continue;
                hits.add(new KbVectorHit(messageId, payload.path("chunk_text").asText(""),
                        point.path("score").asDouble(0)));
            }
            return hits;
        } catch (Exception e) {
            throw new IllegalStateException("Qdrant 查询失败: " + errorText(e), e);
        }
    }

    private ObjectNode filter(String groupId, String selfQq, String modelVersion) {
        ObjectNode filter = objectMapper.createObjectNode();
        ArrayNode must = filter.putArray("must");
        must.add(keyword("group_id", groupId));
        must.add(keyword("self_qq", selfQq));
        must.add(keyword("model_version", modelVersion));
        return filter;
    }

    private ObjectNode keyword(String key, String value) {
        ObjectNode condition = objectMapper.createObjectNode();
        condition.put("key", key);
        condition.putObject("match").put("value", value);
        return condition;
    }

    private ObjectNode keyword(String key, long value) {
        ObjectNode condition = objectMapper.createObjectNode();
        condition.put("key", key);
        condition.putObject("match").put("value", value);
        return condition;
    }

    private void deleteByFilter(ObjectNode condition) {
        try {
            ObjectNode body = objectMapper.createObjectNode();
            body.putObject("filter").putArray("must").add(condition);
            executeWrite(() -> restClient.post()
                        .uri("/collections/{collection}/points/delete?wait=true", properties.getQdrant().getCollection())
                        .contentType(MediaType.APPLICATION_JSON)
                        .body(body)
                        .retrieve()
                        .toBodilessEntity());
        } catch (Exception e) {
            throw new IllegalStateException("Qdrant 删除失败: " + errorText(e), e);
        }
    }

    private boolean writeRequired() {
        if (!properties.getQdrant().isEnabled()) return false;
        if (!available()) {
            throw new IllegalStateException("Qdrant 已启用但当前不可用");
        }
        return true;
    }

    private static void executeWrite(Runnable action) {
        Exception last = null;
        for (int attempt = 1; attempt <= 3; attempt++) {
            try {
                action.run();
                return;
            } catch (Exception e) {
                last = e;
                if (attempt == 3 || !retryable(e)) break;
                try {
                    Thread.sleep(100L * attempt);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }
        if (last instanceof RuntimeException runtime) throw runtime;
        throw new IllegalStateException(last);
    }

    private static boolean retryable(Exception e) {
        if (e instanceof ResourceAccessException) return true;
        return e instanceof RestClientResponseException response && response.getStatusCode().is5xxServerError();
    }

    private static String errorText(Exception e) {
        if (e instanceof RestClientResponseException response) {
            String body = response.getResponseBodyAsString();
            return response.getStatusCode() + " " + (body.length() > 500 ? body.substring(0, 500) : body);
        }
        return e.getMessage();
    }
}
