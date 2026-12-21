package com.qqai.kb;

import java.util.ArrayList;
import java.util.List;

/**
 * 消息正文切片：默认 512 字、重叠 64 字。
 *
 * <p>聊天消息通常只有几十字，切成 1 片；官方公告/转发等长文本才会多片。</p>
 */
public final class KbChunker {

    public static final int DEFAULT_CHUNK_CHARS = 512;
    public static final int DEFAULT_OVERLAP_CHARS = 64;
    /** 单条消息最多切片数，防止异常长文本把队列拖死。 */
    public static final int MAX_CHUNKS = 8;

    private KbChunker() {
    }

    public static List<String> split(String content) {
        String cleaned = clean(content);
        if (cleaned.length() < 2) {
            return List.of();
        }
        int chunk = DEFAULT_CHUNK_CHARS;
        int overlap = DEFAULT_OVERLAP_CHARS;
        int step = chunk - overlap;
        List<String> parts = new ArrayList<>();
        for (int start = 0; start < cleaned.length() && parts.size() < MAX_CHUNKS; start += step) {
            int safeStart = start;
            if (safeStart > 0 && Character.isLowSurrogate(cleaned.charAt(safeStart))) {
                safeStart--;
            }
            int end = Math.min(cleaned.length(), safeStart + chunk);
            if (end < cleaned.length() && Character.isLowSurrogate(cleaned.charAt(end))) {
                end--;
            }
            String part = cleaned.substring(safeStart, end).trim();
            if (!part.isEmpty()) {
                parts.add(part);
            }
            if (end >= cleaned.length()) {
                break;
            }
        }
        return parts;
    }

    /** 去掉 CQ 码与多余空白；纯占位符内容返回空串。 */
    public static String clean(String content) {
        if (content == null) return "";
        String s = content.replaceAll("\\[CQ:[^\\]]+]", " ");
        s = s.replaceAll("\\[图片已过期]|\\[视频已过期]|\\[媒体已过期]|\\[语音转码失败]", " ");
        s = s.replaceAll("\\s+", " ").trim();
        // 纯图片路径 / 纯链接没有语义，索引了只会污染向量空间
        if (s.matches("^(/?images?/\\S+|/uploads/\\S+|https?://\\S+)$")) {
            return "";
        }
        return s;
    }
}
