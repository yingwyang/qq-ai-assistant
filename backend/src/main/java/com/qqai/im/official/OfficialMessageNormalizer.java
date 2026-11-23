package com.qqai.im.official;

import com.fasterxml.jackson.databind.JsonNode;

/** 官方消息字段 -> 项目统一字段的纯函数归一化。 */
public final class OfficialMessageNormalizer {

    private static final com.fasterxml.jackson.databind.ObjectMapper MAPPER = new com.fasterxml.jackson.databind.ObjectMapper();

    private OfficialMessageNormalizer() {}

    public static String extractText(JsonNode d, String botName) {
        int messageType = d.path("message_type").asInt(0);
        if (messageType == 103) {
            // 引用消息：content 才是作者正文；msg_elements 是被引用内容。
            // 若事件把正文放在非引用元素里（有的客户端会这样），优先用正文元素。
            String body = firstBodyTextOutsideQuote(d.path("msg_elements"), 0);
            if (!body.isBlank()) return cleanMentions(d, body, botName);
        }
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

    /** 只在「引用元素之外」找正文，避免把被引用内容当成作者正文。 */
    private static String firstBodyTextOutsideQuote(JsonNode elements, int depth) {
        if (elements == null || !elements.isArray() || depth > 4) return "";
        for (JsonNode e : elements) {
            int mt = e.path("message_type").asInt(0);
            boolean quote = mt == 103 || "quote".equals(e.path("type").asText(""));
            if (!quote) {
                String content = e.path("content").asText("");
                if (!content.isBlank()) return content;
                String nested = firstBodyTextOutsideQuote(e.path("msg_elements"), depth + 1);
                if (!nested.isBlank()) return nested;
            }
        }
        return "";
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
        String content = e.path("content").asText("");
        if (content.isBlank()) {
            // 有的客户端把转发子消息正文放在嵌套 msg_elements 里
            content = collectNestedText(e.path("msg_elements"), 0).trim();
        }
        if (content.isBlank()) {
            content = attachmentPlaceholder(e.path("attachments"));
        }
        child.put("content", content);
        int mt = e.path("message_type").asInt(0);
        child.put("messageType", mt == 3 ? "APP" : mt == 102 ? "FORWARD" : "TEXT");
    }

    private static String collectNestedText(JsonNode elements, int depth) {
        if (elements == null || !elements.isArray() || depth > 4) return "";
        StringBuilder sb = new StringBuilder();
        for (JsonNode child : elements) {
            String text = child.path("content").asText("");
            if (!text.isBlank()) {
                sb.append(text);
            } else {
                sb.append(collectNestedText(child.path("msg_elements"), depth + 1));
            }
        }
        return sb.toString();
    }

    private static String attachmentPlaceholder(JsonNode attachments) {
        if (attachments == null || !attachments.isArray() || attachments.isEmpty()) return "";
        String ct = attachments.get(0).path("content_type").asText("");
        if (ct.startsWith("image/")) return "[图片]";
        if (ct.startsWith("video/")) return "[视频]";
        if ("voice".equals(ct) || ct.startsWith("audio/")) return "[语音]";
        return "[文件]";
    }

    public static JsonNode extractQuote(JsonNode d) {
        boolean top = d.path("message_type").asInt(0) == 103;
        return findQuote(d.path("msg_elements"), 0, top, d.path("content").asText(""));
    }

    private static JsonNode findQuote(JsonNode elements, int depth, boolean topLevel, String outerContent) {
        if (elements == null || !elements.isArray() || depth > 4) return null;
        // 1. 显式引用元素优先（message_type=103 / type=quote），避免把作者正文误当引用
        for (JsonNode e : elements) {
            int mt = e.path("message_type").asInt(-1);
            if (mt == 103 || "quote".equals(e.path("type").asText(""))) {
                JsonNode q = quoteNode(e, outerContent);
                if (q != null) return q;
            }
        }
        // 2. 递归查找嵌套的显式引用
        for (JsonNode e : elements) {
            JsonNode found = findQuote(e.path("msg_elements"), depth + 1, false, outerContent);
            if (found != null) return found;
        }
        // 3. 兜底：顶层就是 103，但客户端把被引用内容平铺在 msg_elements 里
        if (topLevel) {
            for (JsonNode e : elements) {
                JsonNode q = quoteNode(e, outerContent);
                if (q != null) return q;
            }
        }
        return null;
    }

    /** 由一个元素构造引用节点；内容为空或与作者正文相同则返回 null。 */
    private static JsonNode quoteNode(JsonNode e, String outerContent) {
        String content = quoteContent(e, 0);
        if (content.isBlank() || content.equals(outerContent)) return null;
        JsonNode author = e.path("author");
        String nickname = author.path("username").asText(author.path("member_nickname").asText(""));
        com.fasterxml.jackson.databind.node.ObjectNode q =
                com.fasterxml.jackson.databind.node.JsonNodeFactory.instance.objectNode();
        q.put("nickname", nickname);
        q.put("content", content);
        return q;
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
