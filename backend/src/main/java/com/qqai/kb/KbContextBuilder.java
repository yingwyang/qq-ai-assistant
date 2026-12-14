package com.qqai.kb;

import org.springframework.stereotype.Component;

import java.time.format.DateTimeFormatter;
import java.util.List;

/**
 * 把检索片段拼成提示词里的「证据块」。
 *
 * <p>约定：证据块只拼在本轮 user message 前面，不写人格、不写 system；
 * 编号与片段顺序一一对应，模型引用时必须使用这些编号。</p>
 */
@Component
public class KbContextBuilder {

    private static final DateTimeFormatter TIME_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    public String build(String question, List<KbSnippet> snippets, int maxChars) {
        if (snippets == null || snippets.isEmpty()) {
            return question;
        }
        StringBuilder sb = new StringBuilder(256 + snippets.size() * 120);
        sb.append("[群历史相关片段]（仅本轮有效，历史轮次中的证据块已失效）\n");
        int index = 1;
        for (KbSnippet snippet : snippets) {
            sb.append('[').append(index++).append("] ");
            if (snippet.sendTime() != null) {
                sb.append(TIME_FORMAT.format(snippet.sendTime())).append(' ');
            }
            sb.append(snippet.sender() == null ? "群成员" : snippet.sender()).append(": ");
            sb.append(clip(snippet.content(), maxChars)).append('\n');
        }
        sb.append("\n[本次问题]\n").append(question == null ? "" : question).append('\n');
        sb.append("""

                [回答要求]
                1. 只依据上面的片段回答；片段不足时明确说“群记录里没有相关内容”，不要推测。
                2. 引用时在句末标注 [1][2]，编号必须来自上面，禁止编造。
                3. 不要编造消息 ID、时间、发言人；不确定就说不确定。
                """);
        return sb.toString();
    }

    private static String clip(String text, int maxChars) {
        if (text == null) return "";
        int limit = Math.max(20, maxChars);
        return text.length() <= limit ? text : text.substring(0, limit) + "…";
    }
}
