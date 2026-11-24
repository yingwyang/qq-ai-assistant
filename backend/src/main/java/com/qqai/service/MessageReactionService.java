package com.qqai.service;

import com.qqai.entity.MessageReaction;
import com.qqai.repository.MessageReactionRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;

/**
 * 消息表情回应的读写与汇总。
 *
 * <p>存储口径：网页贴/取消写 (message, emoji, user_qq) 一行；
 * 入站 notice 只给总数，写 {@code user_qq = ""} 的聚合行。
 * 对外 Summary 把同一 emoji 的 count 相加。</p>
 */
@Service
public class MessageReactionService {

    private final MessageReactionRepository repository;

    public MessageReactionService(MessageReactionRepository repository) {
        this.repository = repository;
    }

    /**
     * 网页贴/取消表情。只维护「按 emoji 的聚合行」（user_qq 为空）：
     * set=true 计数至少为 1，set=false 直接删行。
     *
     * <p>不按用户存行：QQ 的 notice 给的是总数，按用户存会与 notice 的计数重复相加；
     * 网页只需要展示数量，谁贴的暂不落库。</p>
     */
    @Transactional
    public void toggleSelf(Long messageDbId, String emojiId, String userQq, boolean set) {
        if (messageDbId == null || emojiId == null || emojiId.isBlank()) return;
        Optional<MessageReaction> existing =
                repository.findByMessageDbIdAndEmojiIdAndUserQq(messageDbId, emojiId, "");
        if (set) {
            MessageReaction r = existing.orElseGet(() -> {
                MessageReaction n = new MessageReaction();
                n.setMessageDbId(messageDbId);
                n.setEmojiId(emojiId);
                n.setUserQq("");
                return n;
            });
            if (r.getCount() < 1) r.setCount(1);
            repository.save(r);
        } else {
            existing.ifPresent(repository::delete);
        }
    }

    /** 入站 notice：按 emoji 覆盖聚合计数（count<=0 删除该聚合行）。 */
    @Transactional
    public void applyInboundCount(Long messageDbId, String emojiId, int count) {
        if (messageDbId == null || emojiId == null || emojiId.isBlank()) return;
        Optional<MessageReaction> existing =
                repository.findByMessageDbIdAndEmojiIdAndUserQq(messageDbId, emojiId, "");
        if (count <= 0) {
            existing.ifPresent(repository::delete);
            return;
        }
        MessageReaction r = existing.orElseGet(() -> {
            MessageReaction n = new MessageReaction();
            n.setMessageDbId(messageDbId);
            n.setEmojiId(emojiId);
            n.setUserQq("");
            return n;
        });
        r.setCount(count);
        repository.save(r);
    }

    /** 单条消息的汇总：[{emojiId, count}]，按数量降序。 */
    @Transactional(readOnly = true)
    public List<Map<String, Object>> summary(Long messageDbId) {
        if (messageDbId == null) return List.of();
        return summarize(repository.findByMessageDbIdIn(List.of(messageDbId))).getOrDefault(messageDbId, List.of());
    }

    /** 批量汇总，供消息列表一次性回填。 */
    @Transactional(readOnly = true)
    public Map<Long, List<Map<String, Object>>> summaryFor(Collection<Long> messageDbIds) {
        if (messageDbIds == null || messageDbIds.isEmpty()) return Map.of();
        return summarize(repository.findByMessageDbIdIn(messageDbIds));
    }

    private Map<Long, List<Map<String, Object>>> summarize(List<MessageReaction> rows) {
        Map<Long, Map<String, Integer>> grouped = new HashMap<>();
        for (MessageReaction r : rows) {
            grouped.computeIfAbsent(r.getMessageDbId(), k -> new LinkedHashMap<>())
                    .merge(r.getEmojiId(), Math.max(1, r.getCount()), Integer::sum);
        }
        Map<Long, List<Map<String, Object>>> out = new HashMap<>();
        grouped.forEach((msgId, byEmoji) -> {
            List<Map<String, Object>> list = new ArrayList<>();
            byEmoji.entrySet().stream()
                    .sorted((a, b) -> b.getValue() - a.getValue())
                    .forEach(e -> {
                        Map<String, Object> m = new LinkedHashMap<>();
                        m.put("emojiId", e.getKey());
                        m.put("count", e.getValue());
                        list.add(m);
                    });
            out.put(msgId, list);
        });
        return out;
    }
}
