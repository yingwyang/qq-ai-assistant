package com.qqai.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * TTS 文本清洗测试。
 *
 * 背景（2026-10-19 线上问题）：聊天里点「朗读」时，消息原文是带 Markdown 结构、
 * HTML 实体和引号的摘要，清洗不彻底会让 TTS 断句很碎，线上日志里能看到
 * 「情况。，群氛围」「大量"草！给我杀！"」这类形态。
 *
 * 约定：交给 GPT-SoVITS 的文本必须是「可直接朗读的口语文本」——
 * 无引号、无实体、无列表符号、无「。，」这类连用标点。
 */
class TtsTextCleaningTest {

    private final GptSovitsService service = new GptSovitsService();

    @Test
    @DisplayName("引号与 HTML 实体必须去掉，不能把 &91; 读出来")
    void stripsQuotesAndEntities() {
        String out = service.cleanTextForTTS("&#91;TOC&#93; 他说\"你好\"，然后走了");
        assertFalse(out.contains("\""), "直引号应被去除: " + out);
        assertFalse(out.contains("&"), "实体应被解码或去除: " + out);
        assertTrue(out.contains("你好"), "正文必须保留: " + out);
    }

    @Test
    @DisplayName("「。，」这类连用标点必须收敛成「。」")
    void collapsesPunctuationRuns() {
        String out = service.cleanTextForTTS("互动情况。，群氛围活跃。，同时伴随调侃。");
        assertFalse(out.contains("。，"), "不应出现「。，」: " + out);
        assertFalse(out.contains("，，"), "不应出现连续逗号: " + out);
    }

    @Test
    @DisplayName("项目符号·与顿号转逗号，冒号转逗号")
    void normalizesSeparators() {
        String out = service.cleanTextForTTS("· 近期主题：电竞\n· 群氛围：活跃");
        assertFalse(out.contains("·"), "项目符号应被转换: " + out);
        assertFalse(out.contains("："), "冒号应转成逗号: " + out);
    }

    @Test
    @DisplayName("项目符号 - 必须去掉，否则会被读成「减」")
    void stripsHyphenBullets() {
        String out = service.cleanTextForTTS("群聊速览，- 近期主题，群友们讨论。\n- 群氛围，活跃");
        assertFalse(out.contains("- "), "句中项目符号应被去除: " + out);
        assertFalse(out.contains("减"), "不应出现「减」: " + out);
        assertTrue(out.contains("近期主题") && out.contains("群氛围"), out);
    }

    @Test
    @DisplayName("真实摘要文本：清洗后不含引号/实体/列表符，且保留正文")
    void cleansRealSummary() {
        String raw = "&#91;TOC&#93;\n群聊速览\n· 近期主题：群友们围绕电竞展开讨论。\n"
                + "· 群氛围：活跃，大量\"草！给我杀！\"等言语。\n"
                + "· 热点话题：\n1. \"TheShy\"选手表现\n2. \"伊洛\"教学方法";
        String out = service.cleanTextForTTS(raw);
        assertFalse(out.contains("\""), out);
        assertFalse(out.contains("&"), out);
        assertFalse(out.contains("·"), out);
        assertTrue(out.contains("群聊速览"), out);
        assertTrue(out.contains("TheShy"), "英文专有名词应保留: " + out);
        assertTrue(out.length() > 20, out);
    }

    @Test
    @DisplayName("行内代码中的路径、下划线、斜杠和操作符原样保留")
    void preservesInlineCodeData() {
        String code = "GET /__dsh_voice_read/tts";
        String out = service.cleanTextForTTS("调用 `" + code + "` 取得语音，表达式 `2 * 3` 和 `a < b` 保持原样。");
        assertTrue(out.contains(code), "路径不得被删下划线或把斜杠换成或: " + out);
        assertTrue(out.contains("2 * 3"), "乘号不得被当 Markdown 删除: " + out);
        assertTrue(out.contains("a < b"), "比较符不得被当 HTML 标签删除: " + out);
        assertFalse(out.contains("dshvoiceread"), out);
        assertFalse(out.contains("或dsh_voice_read"), out);
        String literals = service.cleanTextForTTS("代码 `a &amp;&amp; b` 与 `x &lt; y`，正文 &amp; 仍解码。");
        assertTrue(literals.contains("a &amp;&amp; b"), "代码里的实体字面量不得被二次解码: " + literals);
        assertTrue(literals.contains("x &lt; y"), literals);
        assertTrue(literals.contains("正文 & 仍解码"), literals);
    }

    @Test
    @DisplayName("snake_case、双下划线标识符、版本号、比较和乘法保真")
    void preservesIdentifiersAndMath() {
        String raw = "字段 qqai_token 和 user_id；比较 a < b 与 x > y；乘除 2 * 3；版本 1.2.3。"
                + "标识 __init__.py、__name__ 与 C# issue #123。";
        String out = service.cleanTextForTTS(raw);
        for (String expected : new String[]{"qqai_token", "user_id", "a < b", "x > y", "2 * 3",
                "1.2.3", "__init__.py", "__name__", "C# issue #123"}) {
            assertTrue(out.contains(expected), "丢失原文数据「" + expected + "」: " + out);
        }
    }

    @Test
    @DisplayName("裸 URL 与 Windows/POSIX 路径不被标点归一改坏")
    void preservesBareUrlsAndPaths() {
        String raw = "网址 https://example.com/a_b ，文件 D:/ai/test_file.py ，缓存 /uploads/tts/a_b.wav 。";
        String out = service.cleanTextForTTS(raw);
        assertTrue(out.contains("https://example.com/a_b"), out);
        assertTrue(out.contains("D:/ai/test_file.py"), out);
        assertTrue(out.contains("/uploads/tts/a_b.wav"), out);
        assertFalse(out.contains("或uploads或tts"), out);
        assertFalse(out.contains("https，"), out);
    }

    @Test
    @DisplayName("真正成对的 Markdown 强调符仍清理，但数学乘号与标识符不动")
    void stripsOnlyRealMarkdownEmphasis() {
        String out = service.cleanTextForTTS("这是 **重点** 和 *斜体*，以及 _强调_，但 2 * 3 与 snake_case 不动。");
        assertTrue(out.contains("重点") && out.contains("斜体") && out.contains("强调"), out);
        assertFalse(out.contains("**"), out);
        assertFalse(out.contains("*斜体*"), out);
        assertTrue(out.contains("2 * 3"), out);
        assertTrue(out.contains("snake_case"), out);
    }
}
