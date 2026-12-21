package com.qqai.kb;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class KbChunkerTest {

    @Test
    void shortMessageYieldsSingleChunk() {
        List<String> chunks = KbChunker.split("部署方案已经定了，走 Docker");
        assertEquals(1, chunks.size());
        assertEquals("部署方案已经定了，走 Docker", chunks.get(0));
    }

    @Test
    void longMessageSplitsWithOverlap() {
        String text = "一".repeat(1200);
        List<String> chunks = KbChunker.split(text);
        assertEquals(3, chunks.size(), "512 窗口、64 重叠，1200 字应切 3 片");
        assertEquals(512, chunks.get(0).length());
        assertEquals(512, chunks.get(1).length());
    }

    @Test
    void stripsCqCodesAndPlaceholders() {
        String cleaned = KbChunker.clean("[CQ:image,file=abc]部署方案 [图片已过期]  定了");
        assertFalse(cleaned.contains("[CQ:"));
        assertFalse(cleaned.contains("图片已过期"));
        assertTrue(cleaned.contains("部署方案"));
    }

    @Test
    void pureImagePathYieldsNothing() {
        assertTrue(KbChunker.split("/images/images/1121567934/2026-12-13/abc.jpg").isEmpty());
        assertTrue(KbChunker.split("https://example.com/a.png").isEmpty());
        assertTrue(KbChunker.split(
                "[CQ:at,qq=3507832524] [CQ:reply,id=276203189]https://dc.hihivr.top/?filter=vr").isEmpty());
        assertTrue(KbChunker.split("[CQ:at,qq=1] [图片已过期]").isEmpty());
    }

    @Test
    void blankOrPlaceholderOnlyYieldsNothing() {
        assertTrue(KbChunker.split("   ").isEmpty());
        assertTrue(KbChunker.split("[图片已过期] [CQ:image,file=x]").isEmpty());
    }

    @Test
    void chunkBoundaryNeverSplitsSurrogatePair() {
        String text = "a".repeat(511) + "😀" + "b".repeat(700);
        List<String> chunks = KbChunker.split(text);
        assertEquals(3, chunks.size());
        for (String chunk : chunks) {
            for (int i = 0; i < chunk.length(); i++) {
                char c = chunk.charAt(i);
                if (Character.isHighSurrogate(c)) {
                    assertTrue(i + 1 < chunk.length() && Character.isLowSurrogate(chunk.charAt(i + 1)));
                    i++;
                } else {
                    assertFalse(Character.isLowSurrogate(c), "chunk must not start/end with half emoji");
                }
            }
        }
    }
}
