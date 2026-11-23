package com.qqai.im.official;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** 批次 D：归一化健壮性（103 正文、显式引用、嵌套转发）。 */
class OfficialMessageNormalizerRobustnessTest {

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void quoteMessageBodyComesFromContentNotQuotedText() {
        ObjectNode d = mapper.createObjectNode();
        d.put("message_type", 103);
        d.put("content", "我的回复");
        var elements = d.putArray("msg_elements");
        ObjectNode quoted = elements.addObject();
        quoted.put("message_type", 103);
        quoted.put("content", "被引用的话");
        quoted.putObject("author").put("username", "陰陽");

        String text = OfficialMessageNormalizer.extractText(d, "爱莉希雅");
        assertEquals("我的回复", text);

        var quote = OfficialMessageNormalizer.extractQuote(d);
        assertNotNull(quote);
        assertEquals("被引用的话", quote.path("content").asText());
        assertEquals("陰陽", quote.path("nickname").asText());
    }

    @Test
    void explicitQuoteWinsOverSiblingText() {
        ObjectNode d = mapper.createObjectNode();
        d.put("message_type", 103);
        d.put("content", "正文");
        var elements = d.putArray("msg_elements");
        // 作者自己的文本元素排在前面
        ObjectNode own = elements.addObject();
        own.put("message_type", 0);
        own.put("content", "作者自己的文本");
        ObjectNode quoted = elements.addObject();
        quoted.put("message_type", 103);
        quoted.put("content", "真正被引用的内容");
        quoted.putObject("author").put("username", "对方");

        var quote = OfficialMessageNormalizer.extractQuote(d);
        assertNotNull(quote);
        assertEquals("真正被引用的内容", quote.path("content").asText());
        assertEquals("对方", quote.path("nickname").asText());
    }

    @Test
    void forwardChildFallsBackToNestedTextAndAttachment() {
        ObjectNode d = mapper.createObjectNode();
        d.put("message_type", 102);
        d.put("content", "");
        var elements = d.putArray("msg_elements");
        ObjectNode first = elements.addObject();
        first.put("message_type", 0);
        var nested = first.putArray("msg_elements");
        nested.addObject().put("content", "嵌套正文");
        ObjectNode second = elements.addObject();
        second.put("message_type", 0);
        var attachments = second.putArray("attachments");
        attachments.addObject().put("content_type", "image/png");

        var forward = OfficialMessageNormalizer.extractForward(d, "");
        assertNotNull(forward);
        assertEquals(2, forward.size());
        assertEquals("嵌套正文", forward.get(0).path("content").asText());
        assertEquals("[图片]", forward.get(1).path("content").asText());
    }
}
