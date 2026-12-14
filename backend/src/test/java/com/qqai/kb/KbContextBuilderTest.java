package com.qqai.kb;

import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class KbContextBuilderTest {

    private final KbContextBuilder builder = new KbContextBuilder();

    @Test
    void numbersSnippetsAndKeepsQuestionAndRules() {
        List<KbSnippet> snippets = List.of(
                new KbSnippet(101L, LocalDateTime.of(2026, 9, 15, 21, 3), "张三(QQ 123456)", "部署走 Docker", 3.2),
                new KbSnippet(102L, LocalDateTime.of(2026, 9, 16, 11, 20), "李四(QQ 654321)", "方案定了", 2.1));

        String prompt = builder.build("部署方案定了吗", snippets, 300);

        assertTrue(prompt.contains("[群历史相关片段]"));
        assertTrue(prompt.contains("[1] 2026-09-15 21:03 张三(QQ 123456): 部署走 Docker"));
        assertTrue(prompt.contains("[2] 2026-09-16 11:20 李四(QQ 654321): 方案定了"));
        assertTrue(prompt.contains("[本次问题]\n部署方案定了吗"));
        assertTrue(prompt.contains("禁止编造"));
        assertTrue(prompt.contains("[1][2]"));
    }

    @Test
    void clipsLongSnippet() {
        String longText = "长".repeat(400);
        String prompt = builder.build("q", List.of(
                new KbSnippet(1L, null, "甲", longText, 1.0)), 100);

        assertTrue(prompt.contains("…"), "超长片段应被截断");
        assertFalse(prompt.contains(longText));
    }

    @Test
    void emptySnippetsReturnOriginalQuestion() {
        String prompt = builder.build("原问题", List.of(), 300);
        assertTrue(prompt.equals("原问题"));
    }
}
