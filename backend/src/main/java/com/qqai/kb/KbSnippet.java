package com.qqai.kb;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 一条可注入提示词的群历史片段。
 *
 * @param messageId 消息主键（前端用它跳转原消息）
 * @param sendTime  发送时间（格式化后展示）
 * @param sender    展示用发送者，形如 {@code 张三(QQ 123456)}
 * @param content   已截断的正文
 * @param score     检索得分（仅用于排序与调试，不展示给模型）
 * @param neighbors 同群有效消息的前后上下文；仅作背景，检索排名仍以 messageId 锚点为准
 */
public record KbSnippet(
        Long messageId,
        LocalDateTime sendTime,
        String sender,
        String content,
        double score,
        List<KbNeighbor> neighbors) {

    public KbSnippet {
        neighbors = neighbors == null ? List.of() : List.copyOf(neighbors);
    }

    /** 兼容原五参数构造：不带邻域的纯检索片段。 */
    public KbSnippet(Long messageId, LocalDateTime sendTime, String sender, String content, double score) {
        this(messageId, sendTime, sender, content, score, List.of());
    }
}
