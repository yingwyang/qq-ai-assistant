package com.qqai.kb;

import com.qqai.entity.Message;
import com.qqai.entity.MessageEmbedding;
import com.qqai.repository.MessageEmbeddingRepository;
import com.qqai.repository.MessageRepository;
import com.qqai.service.MessageService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 群内检索：关键词（C1）+ 向量（B2）双路召回 → RRF 融合。
 *
 * <p>sidecar 不可用或无索引时自动退化为纯关键词，主链路不受影响。</p>
 */
@Service
public class KbSearchService {

    private static final Logger log = LoggerFactory.getLogger(KbSearchService.class);
    private static final int RRF_K = 60;
    private static final double VECTOR_MIN_SCORE = 0.3;

    private final MessageService messageService;
    private final KbProperties properties;
    private final KbEmbeddingClient embeddingClient;
    private final MessageEmbeddingRepository embeddingRepository;
    private final MessageRepository messageRepository;
    private final KbVectorCache vectorCache;
    private KbNeighborhoodExpander neighborhoodExpander;

    /** 兼容旧测试的构造器：不启用向量缓存。 */
    public KbSearchService(MessageService messageService, KbProperties properties,
                           KbEmbeddingClient embeddingClient,
                           MessageEmbeddingRepository embeddingRepository,
                           MessageRepository messageRepository) {
        this(messageService, properties, embeddingClient, embeddingRepository, messageRepository, null);
    }

    @Autowired
    public KbSearchService(MessageService messageService, KbProperties properties,
                           KbEmbeddingClient embeddingClient,
                           MessageEmbeddingRepository embeddingRepository,
                           MessageRepository messageRepository,
                           KbVectorCache vectorCache) {
        this.messageService = messageService;
        this.properties = properties;
        this.embeddingClient = embeddingClient;
        this.embeddingRepository = embeddingRepository;
        this.messageRepository = messageRepository;
        this.vectorCache = vectorCache;
    }

    public boolean isEnabled() {
        return properties.isEnabled();
    }

    /** Spring 运行时注入；直接构造服务的单测无扩展器时保持纯锚点行为。 */
    @Autowired(required = false)
    public void setNeighborhoodExpander(KbNeighborhoodExpander neighborhoodExpander) {
        this.neighborhoodExpander = neighborhoodExpander;
    }

    /**
     * 生成链路使用：在普通检索结果上补充同群邻域，Top-K 锚点排名不变。
     * 邻域只读、失败不影响锚点；随后用 {@link #evidenceForPrompt(List)} 展开编号。
     */
    /** 账号隔离的生成链路检索；selfQq 对应 messages.self_qq，缺失时不返回任何历史。 */
    public List<KbSnippet> searchWithNeighbors(String groupId, String selfQq, String query, int topK) {
        String account = normalizeSelfQq(selfQq);
        List<KbSnippet> anchors = search(groupId, account, query, topK);
        if (account == null) return List.of();
        return neighborhoodExpander == null ? anchors : neighborhoodExpander.expand(groupId, account, anchors);
    }

    /** 将带邻域的锚点扁平化为与 citations 一一对应的证据序列。 */
    public static List<KbSnippet> evidenceForPrompt(List<KbSnippet> anchors) {
        return KbNeighborhoodExpander.flattenEvidence(anchors);
    }

    /** 按群 + 接收账号隔离的关键词+向量检索；selfQq 缺失时直接返回空，不执行整群扫描。 */
    public List<KbSnippet> search(String groupId, String selfQq, String query, int topK) {
        String account = normalizeSelfQq(selfQq);
        if (!properties.isEnabled() || groupId == null || groupId.isBlank()
                || account == null || query == null || query.isBlank()) {
            return List.of();
        }
        int finalK = topK > 0 ? topK : Math.max(1, properties.getRetrieval().getFinalK());
        int maxChars = Math.max(20, properties.getRetrieval().getMaxChars());

        List<String> terms = KbQueryTerms.extract(query, Math.max(1, properties.getRetrieval().getMaxTerms()));
        Map<Long, Candidate> keyword = keywordCandidates(groupId, account, terms);
        List<VectorHit> vectorHits = vectorCandidates(groupId, account, query);

        if (vectorHits.isEmpty()) {
            return rankKeyword(keyword, query, finalK, maxChars);
        }

        // 关键词与向量各取排名，RRF 融合
        List<Candidate> kwSorted = new ArrayList<>(keyword.values());
        for (Candidate c : kwSorted) c.finish(normalize(query), LocalDateTime.now());
        kwSorted.sort(Comparator.comparingDouble(Candidate::score).reversed());

        Map<Long, Double> rrf = new HashMap<>();
        int kwLimit = Math.max(1, properties.getRetrieval().getHybridKeywordK());
        int kwCount = Math.min(kwSorted.size(), kwLimit);
        for (int i = 0; i < kwCount; i++) {
            rrf.merge(kwSorted.get(i).message.getId(), 1.0 / (RRF_K + i + 1), Double::sum);
        }
        for (int i = 0; i < vectorHits.size(); i++) {
            rrf.merge(vectorHits.get(i).messageId, 1.0 / (RRF_K + i + 1), Double::sum);
        }

        Map<Long, VectorHit> vectorById = new LinkedHashMap<>();
        for (VectorHit hit : vectorHits) vectorById.putIfAbsent(hit.messageId, hit);

        List<Long> ids = new ArrayList<>(rrf.keySet());
        ids.sort(Comparator.comparingDouble((Long id) -> rrf.get(id)).reversed());
        Map<Long, Message> messages = new HashMap<>();
        for (Message m : messageRepository.findAllById(ids)) messages.put(m.getId(), m);

        List<KbSnippet> result = new ArrayList<>();
        for (Long id : ids) {
            Message message = messages.get(id);
            if (message == null || message.isDeleted() || message.isRecalled() || message.isArchived()) continue;
            if (account != null && !account.equals(normalizeSelfQq(message.getSelfQq()))) continue;
            VectorHit hit = vectorById.get(id);
            Candidate candidate = keyword.get(id);
            String text = hit != null ? hit.chunkText
                    : clean(message.getContent());
            result.add(new KbSnippet(id, message.getSendTime(), sender(message),
                    truncate(text, maxChars), rrf.get(id)));
            if (result.size() >= finalK) break;
        }
        return result;
    }

    private Map<Long, Candidate> keywordCandidates(String groupId, String selfQq, List<String> terms) {
        Map<Long, Candidate> merged = new LinkedHashMap<>();
        for (String term : terms) {
            try {
                int recall = Math.max(1, properties.getRetrieval().getRecallPerTerm());
                List<Message> hits = selfQq == null
                        ? messageService.searchMessages(groupId, null, term, recall)
                        : messageService.searchMessages(groupId, selfQq, null, term, recall);
                for (Message message : hits) {
                    if (selfQq != null && !selfQq.equals(normalizeSelfQq(message.getSelfQq()))) continue;
                    Candidate candidate = merged.computeIfAbsent(message.getId(), id -> new Candidate(message));
                    candidate.addTermHit(term, message);
                }
            } catch (Exception e) {
                log.debug("检索词 [{}] 查询失败: {}", term, e.getMessage());
            }
        }
        return merged;
    }

    private List<KbSnippet> rankKeyword(Map<Long, Candidate> merged, String query, int finalK, int maxChars) {
        if (merged.isEmpty()) {
            return List.of();
        }
        String normalizedQuery = normalize(query);
        LocalDateTime now = LocalDateTime.now();
        double minScore = properties.getRetrieval().getMinScore();
        List<Candidate> ranked = new ArrayList<>(merged.values());
        for (Candidate candidate : ranked) candidate.finish(normalizedQuery, now);
        ranked.sort(Comparator.comparingDouble(Candidate::score).reversed());

        List<KbSnippet> result = new ArrayList<>();
        for (Candidate candidate : ranked) {
            if (candidate.score < minScore) continue;
            result.add(new KbSnippet(candidate.message.getId(), candidate.message.getSendTime(),
                    sender(candidate.message), truncate(clean(candidate.message.getContent()), maxChars),
                    candidate.score));
            if (result.size() >= finalK) break;
        }
        return result;
    }

    private List<VectorHit> vectorCandidates(String groupId, String selfQq, String query) {
        try {
            float[] queryVector = embeddingClient.embedOne(query);
            List<KbVectorCache.CachedVector> rows = vectorCache != null
                    ? vectorCache.get(groupId, () -> loadVectorRows(groupId))
                    : loadVectorRows(groupId);
            if (rows == null || rows.isEmpty()) return List.of();
            // 必须在 recall 截断和打分前排除其他账号的消息，否则别的 self_qq 会挤占当前账号的召回名额。
            // 缓存仍保存整群解析后的向量，只按当前账号消息 id 集做轻量过滤，避免重复解析 JSON。
            if (selfQq != null) {
                List<Long> allowedIds = messageRepository.findIdsByGroupIdAndSelfQq(groupId, selfQq);
                if (allowedIds == null || allowedIds.isEmpty()) return List.of();
                Set<Long> allowed = new HashSet<>(allowedIds);
                rows = rows.stream().filter(row -> allowed.contains(row.messageId())).toList();
            }
            List<VectorHit> hits = new ArrayList<>();
            for (KbVectorCache.CachedVector row : rows) {
                float[] vector = row.vector();
                if (vector.length == 0 || vector.length != queryVector.length) continue;
                double score = cosine(queryVector, vector);
                if (score >= VECTOR_MIN_SCORE) {
                    hits.add(new VectorHit(row.messageId(), row.chunkText(), score));
                }
            }
            hits.sort(Comparator.comparingDouble(VectorHit::score).reversed());
            int limit = Math.max(1, properties.getRetrieval().getRecallK());
            return hits.size() > limit ? hits.subList(0, limit) : hits;
        } catch (Exception e) {
            log.debug("向量检索不可用，降级关键词: {}", e.getMessage());
            return List.of();
        }
    }

    /** 从库里读出某群的全部向量并解析成 float[]（缓存未命中时调用）。 */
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

    private float[] parseVector(String json) {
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

    private static String sender(Message message) {
        String nickname = message.getUserNickname() == null || message.getUserNickname().isBlank()
                ? "群成员" : message.getUserNickname().trim();
        String qq = message.getUserQq();
        return qq == null || qq.isBlank() ? nickname : nickname + "(QQ " + qq + ")";
    }

    /** 去掉 CQ 码，保留可读占位，避免把协议串喂给模型。 */
    static String clean(String content) {
        if (content == null) return "";
        String s = content.replaceAll("\\[CQ:[^\\]]+]", "[媒体]");
        return s.replaceAll("\\s+", " ").trim();
    }

    static String truncate(String text, int maxChars) {
        if (text == null) return "";
        return text.length() <= maxChars ? text : text.substring(0, maxChars) + "…";
    }

    private static String normalize(String query) {
        return query.toLowerCase(Locale.ROOT).replaceAll("\\s+", "");
    }

    private static String normalizeSelfQq(String selfQq) {
        return selfQq == null || selfQq.isBlank() ? null : selfQq.trim();
    }

    private record VectorHit(Long messageId, String chunkText, double score) {
    }

    /** 单条候选的累计关键词得分。 */
    private static final class Candidate {
        private final Message message;
        private double score;
        private int termHits;

        private Candidate(Message message) {
            this.message = message;
        }

        private void addTermHit(String term, Message message) {
            String content = message.getContent() == null ? "" : message.getContent().toLowerCase(Locale.ROOT);
            int occurrences = countOccurrences(content, term);
            if (occurrences > 0) {
                score += Math.min(occurrences, 3);
                termHits++;
            }
            String summary = message.getAiSummaryShort();
            if (summary != null && summary.toLowerCase(Locale.ROOT).contains(term)) {
                score += 0.5;
            }
        }

        private void finish(String normalizedQuery, LocalDateTime now) {
            if (normalizedQuery.length() >= 2 && message.getContent() != null
                    && normalize(message.getContent()).contains(normalizedQuery)) {
                score += 2.0;
            }
            if (message.getSendTime() != null) {
                long days = Math.max(0, Duration.between(message.getSendTime(), now).toDays());
                score += 0.5 * Math.exp(-days / 30.0);
            }
            if (termHits > 1) {
                score += 0.3 * (termHits - 1);
            }
        }

        private double score() {
            return score;
        }

        private static int countOccurrences(String haystack, String needle) {
            if (needle.isEmpty()) return 0;
            int count = 0, index = 0;
            while ((index = haystack.indexOf(needle, index)) >= 0) {
                count++;
                index += needle.length();
                if (count >= 5) break;
            }
            return count;
        }
    }
}
