package com.qqai.kb;

import com.qqai.entity.MessageEmbedding;
import com.qqai.repository.MessageEmbeddingRepository;
import com.qqai.repository.MessageRepository;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** 现有 MySQL JSON 向量实现，保留作为基线、回退和影子对比路径。 */
@Service
public class MySqlKbVectorStore implements KbVectorStore {

    private final MessageEmbeddingRepository embeddingRepository;
    private final MessageRepository messageRepository;
    private final KbVectorCache vectorCache;

    public MySqlKbVectorStore(MessageEmbeddingRepository embeddingRepository,
                              MessageRepository messageRepository,
                              KbVectorCache vectorCache) {
        this.embeddingRepository = embeddingRepository;
        this.messageRepository = messageRepository;
        this.vectorCache = vectorCache;
    }

    @Override
    public String name() {
        return "mysql";
    }

    @Override
    public List<KbVectorHit> search(String groupId, String selfQq, float[] queryVector,
                                    int limit, double minScore) {
        if (groupId == null || groupId.isBlank() || queryVector == null || queryVector.length == 0) {
            return List.of();
        }
        List<KbVectorCache.CachedVector> rows = vectorCache != null
                ? vectorCache.get(groupId, () -> loadVectorRows(groupId))
                : loadVectorRows(groupId);
        if (rows == null || rows.isEmpty()) return List.of();

        if (selfQq != null) {
            List<Long> allowedIds = messageRepository.findIdsByGroupIdAndSelfQq(groupId, selfQq);
            if (allowedIds == null || allowedIds.isEmpty()) return List.of();
            Set<Long> allowed = new HashSet<>(allowedIds);
            rows = rows.stream().filter(row -> allowed.contains(row.messageId())).toList();
        }

        List<KbVectorHit> hits = new ArrayList<>();
        for (KbVectorCache.CachedVector row : rows) {
            float[] vector = row.vector();
            if (vector.length != queryVector.length) continue;
            double score = cosine(queryVector, vector);
            if (score >= minScore) {
                hits.add(new KbVectorHit(row.messageId(), row.chunkText(), score));
            }
        }
        hits.sort(Comparator.comparingDouble(KbVectorHit::score).reversed());
        int max = Math.max(1, limit);
        return hits.size() > max ? hits.subList(0, max) : hits;
    }

    private List<KbVectorCache.CachedVector> loadVectorRows(String groupId) {
        List<MessageEmbedding> rows = embeddingRepository.findByGroupId(groupId);
        if (rows == null || rows.isEmpty()) return List.of();
        List<KbVectorCache.CachedVector> out = new ArrayList<>(rows.size());
        for (MessageEmbedding row : rows) {
            float[] vector = parseVector(row.getVector());
            if (vector.length == 0) continue;
            out.add(new KbVectorCache.CachedVector(row.getMessageId(), row.getChunkText(), vector));
        }
        return out;
    }

    private static float[] parseVector(String json) {
        if (json == null || json.isBlank()) return new float[0];
        String trimmed = json.trim();
        if (!trimmed.startsWith("[") || !trimmed.endsWith("]")) return new float[0];
        String[] parts = trimmed.substring(1, trimmed.length() - 1).split(",");
        float[] vector = new float[parts.length];
        try {
            for (int i = 0; i < parts.length; i++) vector[i] = Float.parseFloat(parts[i].trim());
            return vector;
        } catch (NumberFormatException e) {
            return new float[0];
        }
    }

    private static double cosine(float[] a, float[] b) {
        double dot = 0, na = 0, nb = 0;
        for (int i = 0; i < a.length; i++) {
            dot += a[i] * b[i];
            na += a[i] * a[i];
            nb += b[i] * b[i];
        }
        if (na == 0 || nb == 0) return 0;
        return dot / (Math.sqrt(na) * Math.sqrt(nb));
    }
}
