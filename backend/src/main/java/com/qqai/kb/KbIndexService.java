package com.qqai.kb;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.qqai.dto.kb.KbIndexPayload;
import com.qqai.entity.Message;
import com.qqai.entity.MessageEmbedding;
import com.qqai.repository.MessageEmbeddingRepository;
import com.qqai.repository.MessageRepository;
import com.qqai.service.MessageQueueService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 消息 → 切片 → embedding → message_embedding（B1）。
 *
 * <p>幂等：同一消息的切片文本 hash 完全一致时跳过；否则先删后插。</p>
 */
@Service
public class KbIndexService {

    private static final Logger log = LoggerFactory.getLogger(KbIndexService.class);
    private static final int DELETE_BATCH_SIZE = 500;

    /** 只有这些类型的消息 content 才是可检索文本。 */
    private static final java.util.Set<Message.MessageType> INDEXABLE_TYPES =
            java.util.EnumSet.of(Message.MessageType.TEXT, Message.MessageType.AT,
                    Message.MessageType.REPLY, Message.MessageType.APP);

    private final MessageRepository messageRepository;
    private final MessageEmbeddingRepository embeddingRepository;
    private final KbEmbeddingClient embeddingClient;
    private final KbProperties properties;
    private final MessageQueueService messageQueueService;
    private final ObjectMapper objectMapper = new ObjectMapper();

    /** 向量缓存；索引写入/删除后失效，避免检索用到旧向量。 */
    @Autowired(required = false)
    private KbVectorCache vectorCache;

    @Autowired(required = false)
    private KbVectorSyncService vectorSyncService;

    @Autowired(required = false)
    private QdrantKbVectorStore qdrantVectorStore;

    public KbIndexService(MessageRepository messageRepository,
                          MessageEmbeddingRepository embeddingRepository,
                          KbEmbeddingClient embeddingClient,
                          KbProperties properties,
                          MessageQueueService messageQueueService) {
        this.messageRepository = messageRepository;
        this.embeddingRepository = embeddingRepository;
        this.embeddingClient = embeddingClient;
        this.properties = properties;
        this.messageQueueService = messageQueueService;
    }

    public boolean isEnabled() {
        return properties.isEnabled();
    }

    /**
     * 索引单条消息。
     *
     * @return 结果描述：skipped / indexed:N
     * @throws IllegalStateException embedding 服务不可用等技术失败（交给 MQ 重试）
     */
    @Transactional
    public String indexMessage(Long messageId) {
        if (messageId == null) {
            return "skipped";
        }
        Message message = messageRepository.findById(messageId).orElse(null);
        if (message == null || message.isDeleted() || message.isRecalled() || message.isArchived()) {
            embeddingRepository.deleteByMessageId(messageId);
            deleteQdrantByMessageId(messageId);
            invalidateAll();
            return "skipped";
        }
        // 只索引有文本语义的消息；图片/视频/语音/文件/合并转发的 content 多为路径或占位符
        if (message.getMessageType() != null && !INDEXABLE_TYPES.contains(message.getMessageType())) {
            embeddingRepository.deleteByMessageId(messageId);
            deleteQdrantByMessageId(messageId);
            invalidate(message.getGroupId());
            return "skipped";
        }
        if (!properties.isEnabled()) {
            return "skipped";
        }
        List<String> chunks = KbChunker.split(message.getContent());
        if (chunks.isEmpty()) {
            embeddingRepository.deleteByMessageId(messageId);
            deleteQdrantByMessageId(messageId);
            invalidate(message.getGroupId());
            return "skipped";
        }
        List<String> hashes = chunks.stream().map(KbIndexService::sha256).toList();
        List<MessageEmbedding> existing = embeddingRepository.findByMessageIdOrderByChunkIndexAsc(messageId);
        if (existing.size() == chunks.size()) {
            boolean same = true;
            for (int i = 0; i < chunks.size(); i++) {
                if (!hashes.get(i).equals(existing.get(i).getContentHash())) {
                    same = false;
                    break;
                }
            }
            if (same) {
                if (qdrantVectorStore != null) {
                    qdrantVectorStore.upsertMessage(message, existing);
                }
                return "skipped";
            }
        }

        List<float[]> vectors = embeddingClient.embed(chunks);
        if (vectors.size() != chunks.size()) {
            throw new IllegalStateException("embedding 返回数量与切片数不一致");
        }

        embeddingRepository.deleteByMessageId(messageId);
        embeddingRepository.flush();

        LocalDateTime now = LocalDateTime.now();
        List<MessageEmbedding> rows = new ArrayList<>(chunks.size());
        for (int i = 0; i < chunks.size(); i++) {
            MessageEmbedding row = new MessageEmbedding();
            row.setMessageId(messageId);
            row.setGroupId(message.getGroupId());
            row.setChunkIndex(i);
            row.setChunkText(chunks.get(i));
            row.setVector(toJson(vectors.get(i)));
            row.setModel(properties.getEmbedding().getModel());
            row.setDim(vectors.get(i).length);
            row.setContentHash(hashes.get(i));
            row.setCreatedAt(now);
            rows.add(row);
        }
        List<MessageEmbedding> savedRows = embeddingRepository.saveAll(rows);
        if (qdrantVectorStore != null) {
            qdrantVectorStore.upsertMessage(message, savedRows);
        }
        invalidate(message.getGroupId());
        return "indexed:" + rows.size();
    }

    private void invalidate(String groupId) {
        if (vectorCache != null) {
            vectorCache.invalidate(groupId);
        }
    }

    private void invalidateAll() {
        if (vectorCache != null) {
            vectorCache.invalidateAll();
        }
    }

    private void deleteQdrantByMessageId(Long messageId) {
        if (qdrantVectorStore != null) {
            qdrantVectorStore.deleteByMessageId(messageId);
        }
    }

    private void deleteQdrantSafely(Long messageId) {
        try {
            deleteQdrantByMessageId(messageId);
        } catch (Exception e) {
            log.warn("Qdrant 删除消息向量失败 messageId={}: {}", messageId, e.getMessage());
        }
    }

    @Transactional
    public void deleteByMessageId(Long messageId) {
        if (messageId == null) return;
        try {
            embeddingRepository.deleteByMessageId(messageId);
            invalidateAll();
        } catch (Exception e) {
            log.warn("删除消息向量失败 messageId={}: {}", messageId, e.getMessage());
        }
        deleteQdrantSafely(messageId);
    }

    /**
     * 批量删除消息向量。归档等批量链路使用；每批独立提交，部分失败可由
     * {@link KbVectorHealthService} 的巡检清理继续兜底。
     */
    public int deleteByMessageIds(Collection<Long> messageIds) {
        if (messageIds == null || messageIds.isEmpty()) return 0;
        List<Long> ids = messageIds.stream()
                .filter(Objects::nonNull)
                .distinct()
                .toList();
        int deleted = 0;
        for (int start = 0; start < ids.size(); start += DELETE_BATCH_SIZE) {
            int end = Math.min(start + DELETE_BATCH_SIZE, ids.size());
            deleted += embeddingRepository.deleteByMessageIdIn(ids.subList(start, end));
        }
        if (qdrantVectorStore != null) {
            for (Long id : ids) {
                try {
                    qdrantVectorStore.deleteByMessageId(id);
                } catch (Exception e) {
                    log.warn("Qdrant 批量删除消息向量失败 messageId={}: {}", id, e.getMessage());
                }
            }
        }
        if (deleted > 0) {
            invalidateAll();
            log.info("批量删除消息向量完成 messages={} chunks={}", ids.size(), deleted);
        }
        return deleted;
    }

    @Transactional
    public void deleteByGroup(String groupId) {
        if (groupId == null || groupId.isBlank()) return;
        try {
            embeddingRepository.deleteByGroupId(groupId);
            invalidate(groupId);
            if (qdrantVectorStore != null) {
                qdrantVectorStore.deleteByGroup(groupId);
            }
        } catch (Exception e) {
            log.warn("删除群向量失败 groupId={}: {}", groupId, e.getMessage());
        }
    }

    /**
     * 补索引：把群内时间范围内的有效消息投递到 kb.index.queue。
     *
     * @return 投递条数
     */
    public int reindex(String groupId, LocalDateTime start, LocalDateTime end, int limit) {
        if (!properties.isEnabled()) {
            return 0;
        }
        LocalDateTime from = start == null ? LocalDateTime.of(1970, 1, 1, 0, 0) : start;
        LocalDateTime to = end == null ? LocalDateTime.of(2100, 1, 1, 0, 0) : end;
        int size = Math.min(Math.max(limit, 1), 5000);
        List<Long> ids = messageRepository.findIdsForKbIndex(groupId, from, to, size);
        if (vectorSyncService != null) {
            return vectorSyncService.enqueueUpserts(ids);
        }
        for (Long id : ids) {
            messageQueueService.sendKbIndex(new KbIndexPayload(id));
        }
        return ids.size();
    }

    public Map<String, Object> status(String groupId) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("enabled", properties.isEnabled());
        data.put("model", properties.getEmbedding().getModel());
        data.put("dim", properties.getEmbedding().getDim());
        if (groupId == null || groupId.isBlank()) {
            data.put("chunks", embeddingRepository.count());
        }
        if (groupId != null && !groupId.isBlank()) {
            long eligible = messageRepository.countKbEligible(groupId);
            long pending = messageRepository.countKbPending(groupId);
            data.put("groupId", groupId);
            data.put("eligible", eligible);
            data.put("indexed", eligible - pending);
            data.put("pending", pending);
            data.put("chunks", embeddingRepository.countByGroupId(groupId));
        }
        return data;
    }

    private String toJson(float[] vector) {
        try {
            return objectMapper.writeValueAsString(vector);
        } catch (Exception e) {
            throw new IllegalStateException("向量序列化失败: " + e.getMessage(), e);
        }
    }

    static String sha256(String text) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(text.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                sb.append(String.format("%02x", b));
            }
            return sb.toString();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
