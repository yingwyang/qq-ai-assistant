package com.qqai.kb;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 从自然语言问题里抽检索词。
 *
 * <p>没有分词器可用，采用「拉丁/数字整词 + 汉字二元组」策略：
 * 先把标点、语气词切掉，再对长汉字串取 2 字窗口，过滤含虚词的窗口。
 * 例：{@code "上次说的部署方案定了吗"} → {@code ["部署", "署方", "方案"]}。</p>
 */
public final class KbQueryTerms {

    /** 含这些字的二元组基本是虚词/指代，检索价值低。 */
    private static final Set<Character> STOP_CHARS = Set.of(
            '的', '了', '着', '吗', '呢', '吧', '啊', '呀', '哦', '嗯',
            '是', '我', '你', '他', '她', '它', '这', '那', '哪', '谁',
            '什', '么', '怎', '为', '在', '有', '和', '与', '或', '就',
            '都', '也', '还', '又', '很', '太', '更', '最', '不', '没',
            '别', '把', '被', '让', '给', '跟', '从', '向', '对', '以',
            '于', '之', '其', '而', '且', '但', '然', '后', '如', '果',
            '因', '所', '上', '下', '里', '中', '个', '些', '点', '过');

    private KbQueryTerms() {
    }

    public static List<String> extract(String query, int maxTerms) {
        if (query == null || query.isBlank() || maxTerms <= 0) {
            return List.of();
        }
        String normalized = query.toLowerCase().replaceAll("[^\\p{IsHan}a-z0-9]+", " ").trim();
        if (normalized.isEmpty()) {
            return List.of();
        }

        Set<String> candidates = new LinkedHashSet<>();
        for (String token : normalized.split("\\s+")) {
            if (token.isEmpty()) continue;
            if (token.matches("[a-z0-9._-]+")) {
                if (token.length() >= 2) candidates.add(token);
                continue;
            }
            // 汉字串：长度 2~4 的整词 + 2 字窗口
            if (token.length() <= 4 && !hasStopChar(token)) {
                candidates.add(token);
            }
            for (int i = 0; i + 2 <= token.length(); i++) {
                String bigram = token.substring(i, i + 2);
                if (!hasStopChar(bigram)) {
                    candidates.add(bigram);
                }
            }
        }

        List<String> ordered = new ArrayList<>(candidates);
        // 长词优先（更具体），同长度保持出现顺序
        ordered.sort(Comparator.comparingInt(String::length).reversed());
        return ordered.size() > maxTerms ? ordered.subList(0, maxTerms) : ordered;
    }

    private static boolean hasStopChar(String s) {
        for (int i = 0; i < s.length(); i++) {
            if (STOP_CHARS.contains(s.charAt(i))) return true;
        }
        return false;
    }
}
