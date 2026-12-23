package com.qqai.kb;

import com.qqai.entity.Message;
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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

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
    private final MessageRepository messageRepository;
    private final MySqlKbVectorStore mysqlVectorStore;
    private final QdrantKbVectorStore qdrantVectorStore;
    private final KbVectorShadowMetrics shadowMetrics;
    private KbNeighborhoodExpander neighborhoodExpander;

    /** 兼容旧测试的构造器：不启用向量缓存。 */
    public KbSearchService(MessageService messageService, KbProperties properties,
                           KbEmbeddingClient embeddingClient,
                           MessageEmbeddingRepository embeddingRepository,
                           MessageRepository messageRepository) {
        this(messageService, properties, embeddingClient, messageRepository,
                new MySqlKbVectorStore(embeddingRepository, messageRepository, null),
                null, new KbVectorShadowMetrics());
    }

    public KbSearchService(MessageService messageService, KbProperties properties,
                           KbEmbeddingClient embeddingClient,
                           MessageEmbeddingRepository embeddingRepository,
                           MessageRepository messageRepository,
                           KbVectorCache vectorCache) {
        this(messageService, properties, embeddingClient, messageRepository,
                new MySqlKbVectorStore(embeddingRepository, messageRepository, vectorCache),
                null, new KbVectorShadowMetrics());
    }

    @Autowired
    public KbSearchService(MessageService messageService, KbProperties properties,
                           KbEmbeddingClient embeddingClient,
                           MessageRepository messageRepository,
                           MySqlKbVectorStore mysqlVectorStore,
                           QdrantKbVectorStore qdrantVectorStore,
                           KbVectorShadowMetrics shadowMetrics) {
        this.messageService = messageService;
        this.properties = properties;
        this.embeddingClient = embeddingClient;
        this.messageRepository = messageRepository;
        this.mysqlVectorStore = mysqlVectorStore;
        this.qdrantVectorStore = qdrantVectorStore;
        this.shadowMetrics = shadowMetrics;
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
        List<KbVectorHit> vectorHits = vectorCandidates(groupId, account, query);

        // 两条路径共用关键词门槛，不能因为向量服务可用就把低分噪声加入证据。
        List<Candidate> kwSorted = new ArrayList<>(keyword.values());
        String normalizedQuery = normalize(query);
        LocalDateTime now = LocalDateTime.now();
        for (Candidate c : kwSorted) c.finish(normalizedQuery, now);
        kwSorted.removeIf(c -> c.score < properties.getRetrieval().getMinScore());
        kwSorted.sort(Comparator.comparingDouble(Candidate::score).reversed());
        if (vectorHits.isEmpty()) return rankKeyword(kwSorted, finalK, maxChars);

        // 每条消息在每一路最多计一次排名。相同分数按召回顺序稳定排序。
        Map<Long, Double> rrf = new LinkedHashMap<>();
        int kwLimit = Math.max(1, properties.getRetrieval().getHybridKeywordK());
        int kwCount = Math.min(kwSorted.size(), kwLimit);
        for (int i = 0; i < kwCount; i++) {
            rrf.merge(kwSorted.get(i).message.getId(), 1.0 / (RRF_K + i + 1), Double::sum);
        }
        Map<Long, KbVectorHit> vectorById = new LinkedHashMap<>();
        for (KbVectorHit hit : vectorHits) vectorById.putIfAbsent(hit.messageId(), hit);
        int rank = 0;
        for (Long id : vectorById.keySet()) {
            rrf.merge(id, 1.0 / (RRF_K + ++rank), Double::sum);
        }

        List<Long> ids = new ArrayList<>(rrf.keySet());
        ids.sort(Comparator.comparingDouble((Long id) -> rrf.get(id)).reversed());
        Map<Long, Message> messages = new HashMap<>();
        for (Message m : messageRepository.findAllById(ids)) messages.put(m.getId(), m);

        List<KbSnippet> result = new ArrayList<>();
        for (Long id : ids) {
            Message message = messages.get(id);
            if (!eligible(message, groupId, account)) continue;
            KbVectorHit hit = vectorById.get(id);
            String text = clean(hit == null ? null : hit.chunkText());
            if (text.isBlank()) text = clean(message.getContent());
            if (text.isBlank()) continue;
            result.add(new KbSnippet(id, message.getSendTime(), sender(message),
                    truncate(text, maxChars), rrf.get(id)));
            if (result.size() >= finalK) break;
        }
        return result;
    }

    /** 点击引用时按当前状态重新核对原文，避免把历史检索片段当成仍可见的原文。 */
    public java.util.Optional<KbSnippet> evidence(String groupId, String selfQq, Long messageId) {
        String account = normalizeSelfQq(selfQq);
        if (!properties.isEnabled() || account == null || groupId == null || groupId.isBlank() || messageId == null) {
            return java.util.Optional.empty();
        }
        return messageService.getMessageById(messageId)
                .filter(m -> eligible(m, groupId, account))
                .filter(m -> m.getContent() != null && !m.getContent().isBlank())
                .map(m -> new KbSnippet(m.getId(), m.getSendTime(), sender(m), m.getContent(), 0));
    }

    private static boolean eligible(Message message, String groupId, String selfQq) {
        return message != null && message.getId() != null && groupId.equals(message.getGroupId())
                && selfQq.equals(normalizeSelfQq(message.getSelfQq()))
                && !message.isDeleted() && !message.isRecalled() && !message.isArchived();
    }

    private Map<Long, Candidate> keywordCandidates(String groupId, String selfQq, List<String> terms) {
        Map<Long, Candidate> merged = new LinkedHashMap<>();
        for (String term : terms) {
            try {
                int recall = Math.max(1, properties.getRetrieval().getRecallPerTerm());
                List<Message> hits = messageService.searchMessages(groupId, selfQq, null, term, recall);
                for (Message message : hits) {
                    if (!eligible(message, groupId, selfQq)) continue;
                    Candidate candidate = merged.computeIfAbsent(message.getId(), id -> new Candidate(message));
                    candidate.addTermHit(term, message);
                }
            } catch (Exception e) {
                log.debug("检索词 [{}] 查询失败: {}", term, e.getMessage());
            }
        }
        return merged;
    }

    private List<KbSnippet> rankKeyword(List<Candidate> ranked, int finalK, int maxChars) {
        List<KbSnippet> result = new ArrayList<>();
        for (Candidate candidate : ranked) {
            String text = clean(candidate.message.getContent());
            if (text.isBlank()) continue;
            result.add(new KbSnippet(candidate.message.getId(), candidate.message.getSendTime(),
                    sender(candidate.message), truncate(text, maxChars),
                    candidate.score));
            if (result.size() >= finalK) break;
        }
        return result;
    }

    private List<KbVectorHit> vectorCandidates(String groupId, String selfQq, String query) {
        try {
            float[] queryVector = embeddingClient.embedOne(query);
            int limit = Math.max(1, properties.getRetrieval().getRecallK());
            KbProperties.VectorMode mode = properties.getQdrant().getMode();
            if (mode == KbProperties.VectorMode.QDRANT) {
                if (qdrantVectorStore == null || !qdrantVectorStore.available()) return List.of();
                return qdrantVectorStore.search(groupId, selfQq, queryVector, limit, VECTOR_MIN_SCORE);
            }
            if (mode == KbProperties.VectorMode.SHADOW) {
                List<KbVectorHit> mysql = searchSafely(mysqlVectorStore, groupId, selfQq,
                        queryVector, limit, VECTOR_MIN_SCORE);
                List<KbVectorHit> qdrant = qdrantVectorStore != null && qdrantVectorStore.available()
                        ? searchSafely(qdrantVectorStore, groupId, selfQq, queryVector, limit, VECTOR_MIN_SCORE)
                        : List.of();
                if (shadowMetrics != null) shadowMetrics.compare(mysql, qdrant, limit);
                return mysql;
            }
            return searchSafely(mysqlVectorStore, groupId, selfQq, queryVector, limit, VECTOR_MIN_SCORE);
        } catch (Exception e) {
            log.debug("向量检索不可用，降级关键词: {}", e.getMessage());
            return List.of();
        }
    }

    private List<KbVectorHit> searchSafely(KbVectorStore store, String groupId, String selfQq,
                                           float[] queryVector, int limit, double minScore) {
        if (store == null) return List.of();
        try {
            return store.search(groupId, selfQq, queryVector, limit, minScore);
        } catch (Exception e) {
            log.debug("{} 向量检索失败: {}", store.name(), e.getMessage());
            return List.of();
        }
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
