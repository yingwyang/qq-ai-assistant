package com.qqai.kb;

import java.time.LocalDateTime;

/**
 * 命中消息的同群邻域背景。
 *
 * @param offset 相对锚点的消息顺序，负数表示在锚点之前（-1 为紧邻上一条），正数表示之后
 */
public record KbNeighbor(
        Long messageId,
        LocalDateTime sendTime,
        String sender,
        String content,
        int offset) {
}
