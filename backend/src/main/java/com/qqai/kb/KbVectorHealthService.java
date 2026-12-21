package com.qqai.kb;

import com.qqai.repository.MessageEmbeddingRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * message_embedding 的保守巡检与失效向量清理。
 *
 * <p>只处理消息事实源已经删除、撤回、归档或不存在的切片。重复内容、其他账号或
 * 模型差异不会在这里自动删除，避免把仍有效的群/账号语义误清理。</p>
 */
@Service
public class KbVectorHealthService {

    private static final Logger log = LoggerFactory.getLogger(KbVectorHealthService.class);
    private static final long HEALTH_CACHE_MILLIS = 60_000L;
    private static final int TOP_LIMIT = 10;

    private final MessageEmbeddingRepository embeddingRepository;
    private final KbProperties properties;
    private final KbVectorCache vectorCache;
    private final QdrantKbVectorStore qdrantVectorStore;

    private volatile Map<String, Object> cachedHealth;
    private volatile long cachedAtMs;
    private volatile Instant lastCleanupAt;
    private volatile int lastCleanupDeleted;
    private volatile String lastCleanupError;

    public KbVectorHealthService(MessageEmbeddingRepository embeddingRepository,
                                 KbProperties properties,
                                 KbVectorCache vectorCache,
                                 QdrantKbVectorStore qdrantVectorStore) {
        this.embeddingRepository = embeddingRepository;
        this.properties = properties;
        this.vectorCache = vectorCache;
        this.qdrantVectorStore = qdrantVectorStore;
    }

    /** 每 6 小时默认巡检一次；每次批量提交，避免大表清理形成长事务。 */
    @Scheduled(cron = "${kb.maintenance.cleanup-cron:0 15 */6 * * ?}")
    public void scheduledCleanup() {
        if (!properties.getMaintenance().isEnabled()) {
            return;
        }
        try {
            Map<String, Object> result = cleanupNow();
            int deleted = ((Number) result.get("deleted")).intValue();
            if (deleted > 0) {
                log.info("向量巡检清理完成: {}", result);
            }
        } catch (Exception e) {
            lastCleanupAt = Instant.now();
            lastCleanupDeleted = 0;
            lastCleanupError = e.getMessage();
            log.error("向量巡检清理失败，等待下一轮重试: {}", e.getMessage(), e);
        }
    }

    /** 管理员手动触发，返回本次批量清理结果。 */
    public Map<String, Object> cleanupNow() {
        if (properties.getQdrant().isEnabled()
                && (qdrantVectorStore == null || !qdrantVectorStore.available())) {
            throw new IllegalStateException("Qdrant 已启用但当前不可用，暂不清理失效向量");
        }
        int batchSize = Math.max(1, Math.min(properties.getMaintenance().getBatchSize(), 5000));
        int maxBatches = Math.max(1, Math.min(properties.getMaintenance().getMaxBatches(), 1000));
        int deleted = 0;
        int batches = 0;
        boolean completed = false;

        for (; batches < maxBatches; batches++) {
            List<Long> staleMessageIds = embeddingRepository.findStaleMessageIds(batchSize);
            if (staleMessageIds == null || staleMessageIds.isEmpty()) {
                completed = true;
                batches++;
                break;
            }
            for (Long messageId : staleMessageIds) {
                qdrantVectorStore.deleteByMessageId(messageId);
            }
            int current = embeddingRepository.deleteStaleBatch(batchSize);
            deleted += current;
            if (current < batchSize) {
                completed = true;
                batches++;
                break;
            }
        }
        if (deleted > 0) {
            vectorCache.invalidateAll();
        }

        lastCleanupAt = Instant.now();
        lastCleanupDeleted = deleted;
        lastCleanupError = null;
        cachedHealth = null;
        cachedAtMs = 0L;

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("deleted", deleted);
        result.put("batches", batches);
        result.put("completed", completed);
        result.put("lastCleanupAt", lastCleanupAt.toString());
        return result;
    }

    /** 管理员健康快照；默认缓存 60 秒，避免轮询接口反复扫描向量表。 */
    public Map<String, Object> health() {
        long now = System.currentTimeMillis();
        Map<String, Object> cached = cachedHealth;
        if (cached != null && now - cachedAtMs < HEALTH_CACHE_MILLIS) {
            return cached;
        }
        Map<String, Object> fresh = audit();
        cachedHealth = fresh;
        cachedAtMs = now;
        return fresh;
    }

    public Map<String, Object> refreshHealth() {
        Map<String, Object> fresh = audit();
        cachedHealth = fresh;
        cachedAtMs = System.currentTimeMillis();
        return fresh;
    }

    private Map<String, Object> audit() {
        List<Object[]> staleRows = embeddingRepository.staleBreakdown();
        Object[] stale = staleRows == null || staleRows.isEmpty() ? new Object[0] : staleRows.get(0);
        long staleTotal = valueAt(stale, 0);
        long missing = valueAt(stale, 1);
        long deleted = valueAt(stale, 2);
        long recalled = valueAt(stale, 3);
        long archived = valueAt(stale, 4);
        long modelMismatch = embeddingRepository.countByModelNot(properties.getEmbedding().getModel());
        long dimMismatch = embeddingRepository.countByDimNot(properties.getEmbedding().getDim());

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("maintenanceEnabled", properties.getMaintenance().isEnabled());
        data.put("model", properties.getEmbedding().getModel());
        data.put("dim", properties.getEmbedding().getDim());
        data.put("total", embeddingRepository.count());
        data.put("stale", staleTotal);
        data.put("staleBreakdown", Map.of(
                "missingMessage", missing,
                "deletedMessage", deleted,
                "recalledMessage", recalled,
                "archivedMessage", archived));
        data.put("modelMismatch", modelMismatch);
        data.put("dimMismatch", dimMismatch);
        data.put("clean", staleTotal == 0 && modelMismatch == 0 && dimMismatch == 0);
        data.put("topGroups", rows(embeddingRepository.topGroups(TOP_LIMIT), "groupId", "chunks"));
        data.put("topAccounts", rows(embeddingRepository.topAccounts(TOP_LIMIT), "selfQq", "chunks"));
        data.put("models", rows(embeddingRepository.modelDistribution(), "model", "dim", "chunks"));
        data.put("lastCleanupAt", lastCleanupAt == null ? null : lastCleanupAt.toString());
        data.put("lastCleanupDeleted", lastCleanupDeleted);
        data.put("lastCleanupError", lastCleanupError);
        return data;
    }

    private static long valueAt(Object[] row, int index) {
        if (row == null || index >= row.length || row[index] == null) return 0L;
        return row[index] instanceof Number number ? number.longValue() : Long.parseLong(row[index].toString());
    }

    private static List<Map<String, Object>> rows(List<Object[]> source, String... keys) {
        List<Map<String, Object>> result = new ArrayList<>();
        if (source == null) return result;
        for (Object[] row : source) {
            Map<String, Object> item = new LinkedHashMap<>();
            for (int i = 0; i < keys.length; i++) {
                Object value = row != null && i < row.length ? row[i] : null;
                if (value instanceof Number number && !"dim".equals(keys[i])) {
                    value = number.longValue();
                }
                item.put(keys[i], value);
            }
            result.add(item);
        }
        return result;
    }
}
