package com.qqai.kb;

import com.qqai.entity.Message;
import com.qqai.service.MessageService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * C1 阶段的关键词检索：把问题拆成检索词，逐个走现有消息搜索，合并后按命中/时新度打分。
 *
 * <p>没有向量召回；B 阶段会在 {@link #search} 内部加入向量通道与 RRF 融合。</p>
 */
@Service
public class KbSearchService {

    private static final Logger log = LoggerFactory.getLogger(KbSearchService.class);

    private final MessageService messageService;
    private final KbProperties properties;

    public KbSearchService(MessageService messageService, KbProperties properties) {
        this.messageService = messageService;
        this.properties = properties;
    }

    public boolean isEnabled() {
        return properties.isEnabled();
    }

    /**
     * @param groupId 群号（检索强制按群隔离）
     * @param query   用户问题
     * @param topK    覆盖配置的 finalK；<=0 时用配置值
     */
    public List<KbSnippet> search(String groupId, String query, int topK) {
        if (!properties.isEnabled() || groupId == null || groupId.isBlank()
                || query == null || query.isBlank()) {
            return List.of();
        }
        int termsLimit = Math.max(1, properties.getRetrieval().getMaxTerms());
        List<String> terms = KbQueryTerms.extract(query, termsLimit);
        if (terms.isEmpty()) {
            return List.of();
        }

        Map<Long, Candidate> merged = new LinkedHashMap<>();
        for (String term : terms) {
            try {
                List<Message> hits = messageService.searchMessages(
                        groupId, null, term, Math.max(1, properties.getRetrieval().getRecallPerTerm()));
                for (Message message : hits) {
                    Candidate candidate = merged.computeIfAbsent(message.getId(),
                            id -> new Candidate(message));
                    candidate.addTermHit(term, message);
                }
            } catch (Exception e) {
                // 单个词失败不影响其它词；C1 阶段只记 debug，避免刷日志
                log.debug("检索词 [{}] 查询失败: {}", term, e.getMessage());
            }
        }
        if (merged.isEmpty()) {
            return List.of();
        }

        String normalizedQuery = normalize(query);
        LocalDateTime now = LocalDateTime.now();
        int finalK = topK > 0 ? topK : Math.max(1, properties.getRetrieval().getFinalK());
        int maxChars = Math.max(20, properties.getRetrieval().getMaxChars());
        double minScore = properties.getRetrieval().getMinScore();

        List<Candidate> ranked = new ArrayList<>(merged.values());
        for (Candidate candidate : ranked) {
            candidate.finish(normalizedQuery, now);
        }
        ranked.sort(Comparator.comparingDouble(Candidate::score).reversed()
                .thenComparing(c -> c.message.getSendTime() == null ? LocalDateTime.MIN : c.message.getSendTime(),
                        Comparator.reverseOrder()));

        List<KbSnippet> result = new ArrayList<>();
        for (Candidate candidate : ranked) {
            if (candidate.score < minScore) continue;
            result.add(new KbSnippet(
                    candidate.message.getId(),
                    candidate.message.getSendTime(),
                    sender(candidate.message),
                    truncate(clean(candidate.message.getContent()), maxChars),
                    candidate.score));
            if (result.size() >= finalK) break;
        }
        return result;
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

    /** 单条候选的累计得分。 */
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
            // 多词同时命中给一点加成，避免单词偶然命中压过真正相关的消息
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
