package com.qqai.kb;

import java.time.LocalDateTime;

/**
 * 一条可注入提示词的群历史片段。
 *
 * @param messageId 消息主键（前端用它跳转原消息）
 * @param sendTime  发送时间（格式化后展示）
 * @param sender    展示用发送者，形如 {@code 张三(QQ 123456)}
 * @param content   已截断的正文
 * @param score     检索得分（仅用于排序与调试，不展示给模型）
 */
public record KbSnippet(
        Long messageId,
        LocalDateTime sendTime,
        String sender,
        String content,
        double score) {
}
