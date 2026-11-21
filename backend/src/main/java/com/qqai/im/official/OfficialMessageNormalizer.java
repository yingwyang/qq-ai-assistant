package com.qqai.im.official;

import com.fasterxml.jackson.databind.JsonNode;

/** 官方消息字段 -> 项目统一字段的纯函数归一化。 */
public final class OfficialMessageNormalizer {

    private static final com.fasterxml.jackson.databind.ObjectMapper MAPPER = new com.fasterxml.jackson.databind.ObjectMapper();

    private OfficialMessageNormalizer() {}

    public static String extractText(JsonNode d, String botName) {
        String direct = d.path("content").asText("");
        if (!direct.isBlank()) return cleanMentions(d, direct, botName);
        StringBuilder sb = new StringBuilder();
        for (String field : new String[]{"message", "msg_elements", "elements"}) {
            JsonNode arr = d.path(field);
            if (!arr.isArray()) continue;
            for (JsonNode e : arr) {
                String t = e.path("type").asText("");
                if (!("text".equals(t) || "at".equals(t))) continue;
                String v = e.path("data").path("text").asText("");
                if (v.isBlank()) v = e.path("text").asText("");
                if (!v.isBlank()) sb.append(v).append(' ');
            }
        }
        return sb.toString().trim();
    }

    public static String cleanMentions(JsonNode d, String text, String botName) {
        String result = text;
        if (botName == null || botName.isBlank()) botName = "机器人";
        for (JsonNode m : d.path("mentions")) {
            String id = m.path("member_openid").asText(m.path("id").asText(""));
            if (id.isBlank()) continue;
            String username = m.path("username").asText("");
            String replacement = m.path("is_you").asBoolean(false)
                    ? "@" + botName
                    : (username.isBlank() ? "" : "@" + username);
            result = result.replace("<@" + id + ">", replacement)
                    .replace("<@!" + id + ">", replacement);
        }
        return result.replace("<@all>", "@全体成员").replaceAll("[ \t]+", " ").trim();
    }

    public static String normalizeFaces(String text) {
        if (text == null) return "";
        return text.replaceAll("<faceType=(\\d+)[^>]*>", "[CQ:face,id=$1]");
    }

    public static JsonNode extractForward(JsonNode d, String text) {
        if (d.path("message_type").asInt(0) != 102) return parseFlatForward(text);
        JsonNode elements = d.path("msg_elements");
        if (!elements.isArray() || elements.isEmpty()) return parseFlatForward(text);
        com.fasterxml.jackson.databind.node.ArrayNode out = MAPPER.createArrayNode();
        for (JsonNode e : elements) {
            JsonNode nested = e.path("msg_elements");
            if (nested.isArray() && !nested.isEmpty()) {
                for (JsonNode child : nested) addForwardChild(out, child);
            } else {
                addForwardChild(out, e);
            }
        }
        return out.isEmpty() ? null : out;
    }

    private static JsonNode parseFlatForward(String text) {
        if (text == null || !text.contains("[群聊的聊天记录]")) return null;
        com.fasterxml.jackson.databind.node.ArrayNode out = MAPPER.createArrayNode();
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("=== 消息 \\d+ ===\\s*(.*?)(?=\\n=== 消息|$)", java.util.regex.Pattern.DOTALL)
                .matcher(text);
        while (m.find()) {
            String block = m.group(1);
            String sender = "";
            java.util.regex.Matcher sm = java.util.regex.Pattern
                    .compile("\\[发送者\\]\\s*(.+?)(?:\\n|$)").matcher(block);
            if (sm.find()) sender = sm.group(1).trim();
            String content = block;
            int ci = block.indexOf("[消息内容]");
            if (ci >= 0) content = block.substring(ci + 6);
            int senderPos = content.indexOf("[发送者]");
            if (senderPos >= 0) content = content.substring(0, senderPos);
            int ref = content.indexOf("[关联消息]");
            if (ref >= 0) content = content.substring(0, ref);
            content = content.replaceFirst("(?s)^\\s*\\[消息内容\\]\\s*", "").trim();
            com.fasterxml.jackson.databind.node.ObjectNode child = out.addObject();
            child.put("userNickname", sender);
            child.put("content", content);
            child.put("messageType", "TEXT");
        }
        return out.isEmpty() ? null : out;
    }

    private static void addForwardChild(com.fasterxml.jackson.databind.node.ArrayNode out, JsonNode e) {
        com.fasterxml.jackson.databind.node.ObjectNode child = out.addObject();
        JsonNode author = e.path("author");
        child.put("userNickname", author.path("username").asText(author.path("member_nickname").asText("")));
        child.put("content", e.path("content").asText(""));
        int mt = e.path("message_type").asInt(0);
        child.put("messageType", mt == 3 ? "APP" : mt == 102 ? "FORWARD" : "TEXT");
    }

    public static JsonNode extractQuote(JsonNode d) {
        boolean top = d.path("message_type").asInt(0) == 103;
        return findQuote(d.path("msg_elements"), 0, top, d.path("content").asText(""));
    }

    private static JsonNode findQuote(JsonNode elements, int depth, boolean topLevel, String outerContent) {
        if (elements == null || !elements.isArray() || depth > 4) return null;
        for (JsonNode e : elements) {
            int mt = e.path("message_type").asInt(-1);
            if (topLevel || mt == 103 || "quote".equals(e.path("type").asText(""))) {
                String content = quoteContent(e, 0);
                JsonNode author = e.path("author");
                String nickname = author.path("username").asText(author.path("member_nickname").asText(""));
                if (!content.isBlank() && !content.equals(outerContent)) {
                    com.fasterxml.jackson.databind.node.ObjectNode q = com.fasterxml.jackson.databind.node.JsonNodeFactory.instance.objectNode();
                    q.put("nickname", nickname);
                    q.put("content", content);
                    return q;
                }
            }
            JsonNode nested = e.path("msg_elements");
            JsonNode found = findQuote(nested, depth + 1, false, outerContent);
            if (found != null) return found;
        }
        return null;
    }

    private static String quoteContent(JsonNode e, int depth) {
        if (e == null || depth > 4) return "";
        String c = normalizeFaces(e.path("content").asText(""));
        if (!c.isBlank()) {
            if (c.contains("[CQ:face")) return "[表情]";
            return c;
        }
        JsonNode attachments = e.path("attachments");
        if (attachments.isArray() && !attachments.isEmpty()) {
            String ct = attachments.get(0).path("content_type").asText("");
            return ct.startsWith("image/") ? "[图片]" : "[附件]";
        }
        JsonNode nested = e.path("msg_elements");
        if (nested.isArray()) {
            for (JsonNode child : nested) {
                String childText = quoteContent(child, depth + 1);
                if (!childText.isBlank()) return childText;
            }
        }
        return "";
    }
}
