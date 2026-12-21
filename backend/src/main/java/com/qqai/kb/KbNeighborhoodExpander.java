package com.qqai.kb;

import com.qqai.entity.Message;
import com.qqai.repository.MessageRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 为检索命中的锚点补充同群前后邻域。只读取仍有效（未删除/撤回/归档）且按稳定
 * {@code (sendTime,id)} 排序的相邻消息，不改变 Top-K 锚点排名。
 *
 * <p>邻域总量受单条/单锚点字符预算限制，按离锚点由近到远分配；某个锚点查询失败
 * 只退化为无邻域，不影响其余检索证据。</p>
 */
@Component
public class KbNeighborhoodExpander {

    private static final Logger log = LoggerFactory.getLogger(KbNeighborhoodExpander.class);
    private static final int EXTRA_FETCH = 4;

    private final MessageRepository messageRepository;
    private final KbProperties properties;

    public KbNeighborhoodExpander(MessageRepository messageRepository, KbProperties properties) {
        this.messageRepository = messageRepository;
        this.properties = properties;
    }

    /** 返回带邻域的新片段列表；锚点 ID、顺序、得分与原检索结果一致。 */
    public List<KbSnippet> expand(String groupId, List<KbSnippet> anchors) {
        return expand(groupId, null, anchors);
    }

    /**
     * 账号隔离的邻域扩展：selfQq 非空时，只取同一接收账号的有效消息，
     * 防止同群不同绑定 QQ 的聊天上下文互相混入。
     */
    public List<KbSnippet> expand(String groupId, String selfQq, List<KbSnippet> anchors) {
        String account = selfQq == null || selfQq.isBlank() ? null : selfQq.trim();
        KbProperties.Retrieval cfg = properties.getRetrieval();
        if (anchors == null || anchors.isEmpty() || groupId == null || groupId.isBlank()
                || !cfg.isNeighborExpansionEnabled()) {
            return anchors == null ? List.of() : anchors;
        }
        int before = Math.max(0, Math.min(10, cfg.getNeighborBefore()));
        int after = Math.max(0, Math.min(10, cfg.getNeighborAfter()));
        if (before == 0 && after == 0) return anchors;
        int maxChars = Math.max(20, Math.min(2000, cfg.getNeighborMaxChars()));
        int totalBudget = Math.max(0, Math.min(5000, cfg.getNeighborTotalChars()));
        if (totalBudget == 0) return anchors;

        List<KbSnippet> out = new ArrayList<>(anchors.size());
        for (KbSnippet anchor : anchors) {
            if (anchor == null || anchor.messageId() == null || anchor.sendTime() == null) {
                if (anchor != null) out.add(anchor);
                continue;
            }
            try {
                List<KbNeighbor> neighbors = load(groupId, account, anchor, before, after, maxChars, totalBudget);
                out.add(new KbSnippet(anchor.messageId(), anchor.sendTime(), anchor.sender(),
                        anchor.content(), anchor.score(), neighbors));
            } catch (Exception e) {
                log.debug("检索邻域扩展失败，仅保留锚点 messageId={}: {}", anchor.messageId(), e.getMessage());
                out.add(anchor);
            }
        }
        return out;
    }

    private List<KbNeighbor> load(String groupId, String selfQq, KbSnippet anchor, int before, int after,
                                  int maxChars, int totalBudget) {
        List<Message> beforeRows = before > 0
                ? (selfQq == null
                        ? messageRepository.findValidNeighborsBefore(groupId, anchor.sendTime(), anchor.messageId(),
                                PageRequest.of(0, before + EXTRA_FETCH))
                        : messageRepository.findValidNeighborsBeforeBySelfQq(groupId, selfQq, anchor.sendTime(),
                                anchor.messageId(), PageRequest.of(0, before + EXTRA_FETCH)))
                : List.of();
        List<Message> afterRows = after > 0
                ? (selfQq == null
                        ? messageRepository.findValidNeighborsAfter(groupId, anchor.sendTime(), anchor.messageId(),
                                PageRequest.of(0, after + EXTRA_FETCH))
                        : messageRepository.findValidNeighborsAfterBySelfQq(groupId, selfQq, anchor.sendTime(),
                                anchor.messageId(), PageRequest.of(0, after + EXTRA_FETCH)))
                : List.of();
        List<Stamped> candidates = new ArrayList<>();
        int offset = 0;
        for (Message m : nonNull(beforeRows)) {
            offset--;
            if (m.getId() == null || m.getId().equals(anchor.messageId())) continue;
            candidates.add(new Stamped(m, offset));
            if (-offset >= before) break;
        }
        offset = 0;
        for (Message m : nonNull(afterRows)) {
            offset++;
            if (m.getId() == null || m.getId().equals(anchor.messageId())) continue;
            candidates.add(new Stamped(m, offset));
            if (offset >= after) break;
        }
        // 先近后远；相距相同时，上一条优先于下一条，保证预算用尽时结果稳定。
        candidates.sort(Comparator.comparingInt((Stamped s) -> Math.abs(s.offset)).thenComparingInt(s -> s.offset));
        int remaining = totalBudget;
        List<KbNeighbor> selected = new ArrayList<>();
        for (Stamped stamped : candidates) {
            if (remaining <= 0) break;
            Message m = stamped.message;
            String text = KbSearchService.clean(m.getContent());
            if (text == null || text.isBlank()) continue;
            String clipped = clipWithinBudget(text, Math.min(maxChars, remaining));
            String sender = sender(m);
            selected.add(new KbNeighbor(m.getId(), m.getSendTime(), sender, clipped, stamped.offset));
            remaining -= clipped.length();
        }
        selected.sort(Comparator.comparingInt(KbNeighbor::offset));
        return List.copyOf(selected);
    }

    /**
     * 将带邻域的锚点展开成「每个原消息一个编号」的证据列表，供提示词与 citations 共用。
     * 先按检索排名保留全部锚点（正文完整程度优先，编号 1..K 稳定），再追加去重的邻域；
     * 同一条消息若既是邻域又是锚点，只保留锚点位置，避免被邻域截断版本覆盖。
     */
    public static List<KbSnippet> flattenEvidence(List<KbSnippet> anchors) {
        if (anchors == null || anchors.isEmpty()) return List.of();
        Map<Long, KbSnippet> unique = new LinkedHashMap<>();
        List<KbSnippet> withoutId = new ArrayList<>();
        for (KbSnippet anchor : anchors) {
            if (anchor == null) continue;
            if (anchor.messageId() != null) {
                unique.putIfAbsent(anchor.messageId(), new KbSnippet(anchor.messageId(), anchor.sendTime(),
                        anchor.sender(), anchor.content(), anchor.score()));
            } else {
                withoutId.add(anchor);
            }
        }
        for (KbSnippet anchor : anchors) {
            if (anchor == null || anchor.messageId() == null) continue;
            for (KbNeighbor neighbor : anchor.neighbors()) {
                if (neighbor.messageId() == null) continue;
                unique.putIfAbsent(neighbor.messageId(), new KbSnippet(neighbor.messageId(), neighbor.sendTime(),
                        neighbor.sender(), neighbor.content(), anchor.score()));
            }
        }
        List<KbSnippet> out = new ArrayList<>(unique.size() + withoutId.size());
        out.addAll(unique.values());
        out.addAll(withoutId);
        return List.copyOf(out);
    }

    private static List<Message> nonNull(List<Message> rows) {
        return rows == null ? List.of() : rows;
    }

    /** 严格不超过预算的截断（省略号计入预算），避免总邻域字符数因省略号溢出。 */
    private static String clipWithinBudget(String text, int budget) {
        if (text.length() <= budget) return text;
        if (budget <= 1) return "…".substring(0, Math.max(0, budget));
        return text.substring(0, budget - 1) + "…";
    }

    private static String sender(Message message) {
        String nickname = message.getUserNickname() == null || message.getUserNickname().isBlank()
                ? "群成员" : message.getUserNickname().trim();
        String qq = message.getUserQq();
        return qq == null || qq.isBlank() ? nickname : nickname + "(QQ " + qq + ")";
    }

    private record Stamped(Message message, int offset) {
    }
}
