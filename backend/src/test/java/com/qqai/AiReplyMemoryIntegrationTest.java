package com.qqai;

import com.qqai.repository.AiReplyTurnRepository;
import com.qqai.service.AiReplyMemoryService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 多轮上下文记忆的仓储集成测试（H2）：验证表映射、查询排序、按会话隔离与超限裁剪。
 */
@SpringBootTest(properties = {
        "qqai.ai-reply-memory.enabled=true",
        "qqai.ai-reply-memory.keep-per-scope=2",
        "qqai.ai-reply-memory.max-turns=5"
})
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class AiReplyMemoryIntegrationTest {

    @Autowired
    private AiReplyMemoryService memoryService;

    @Autowired
    private AiReplyTurnRepository repository;

    @BeforeEach
    void clean() {
        repository.deleteAll();
    }

    @Test
    void recordsAndRendersInChronologicalOrder() {
        memoryService.record("PRIVATE", "private_10001", "10001", "第一问", "第一答");
        memoryService.record("PRIVATE", "private_10001", "10001", "第二问", "第二答");

        String text = memoryService.render("PRIVATE", "private_10001");

        assertTrue(text.contains("第一问"));
        assertTrue(text.contains("第二答"));
        assertTrue(text.indexOf("第一问") < text.indexOf("第二问"), "应按时间正序渲染");
    }

    @Test
    void trimsOldTurnsBeyondKeepPerScope() {
        memoryService.record("GROUP", "1082243522", "10001", "第一问", "第一答");
        memoryService.record("GROUP", "1082243522", "10001", "第二问", "第二答");
        memoryService.record("GROUP", "1082243522", "10001", "第三问", "第三答");

        assertEquals(2, repository.count());
        String text = memoryService.render("GROUP", "1082243522");
        assertFalse(text.contains("第一问"), "最旧的一轮应被裁剪");
        assertTrue(text.contains("第二问"));
        assertTrue(text.contains("第三问"));
    }

    @Test
    void scopesAreIsolated() {
        memoryService.record("PRIVATE", "private_10001", "10001", "私聊问题", "私聊回答");
        memoryService.record("GROUP", "1082243522", "10001", "群聊问题", "群聊回答");

        String priv = memoryService.render("PRIVATE", "private_10001");
        String group = memoryService.render("GROUP", "1082243522");

        assertTrue(priv.contains("私聊问题"));
        assertFalse(priv.contains("群聊问题"));
        assertTrue(group.contains("群聊问题"));
        assertFalse(group.contains("私聊问题"));
    }
}
