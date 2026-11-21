package com.qqai.im.official;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class OfficialMessageNormalizerTest {

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void normalizesFaceAndBotMention() throws Exception {
        JsonNode d = mapper.readTree("""
                {"content":"<@BOT> hi","mentions":[{"member_openid":"BOT","is_you":true}]}
                """);
        String text = OfficialMessageNormalizer.extractText(d, "爱莉希雅");
        assertEquals("@爱莉希雅 hi", text);
        assertEquals("[CQ:face,id=6]", OfficialMessageNormalizer.normalizeFaces("<faceType=6,faceId=\"0\">"));
    }

    @Test
    void extractsNestedQuote() throws Exception {
        JsonNode d = mapper.readTree("""
                {"message_type":103,"content":"reply","msg_elements":[
                  {"message_type":103,"author":{"username":"陰陽"},"msg_elements":[
                    {"content":"被引用内容","message_type":0}
                  ]}
                ]}
                """);
        JsonNode quote = OfficialMessageNormalizer.extractQuote(d);
        assertNotNull(quote);
        assertEquals("陰陽", quote.path("nickname").asText());
        assertEquals("被引用内容", quote.path("content").asText());
    }

    @Test
    void parsesFlatForwardSummary() throws Exception {
        com.fasterxml.jackson.databind.node.ObjectNode d = mapper.createObjectNode();
        d.put("message_type", 102);
        d.put("content", """
                [群聊的聊天记录]
                === 消息 1 ===
                [消息内容] hello
                [发送者] 陰陽""");
        JsonNode forward = OfficialMessageNormalizer.extractForward(d, d.path("content").asText());
        assertNotNull(forward);
        assertEquals(1, forward.size());
        assertEquals("hello", forward.get(0).path("content").asText());
        assertEquals("陰陽", forward.get(0).path("userNickname").asText());
    }
}
