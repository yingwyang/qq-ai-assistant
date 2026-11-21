package com.qqai.im.official;

import com.fasterxml.jackson.databind.JsonNode;
import com.qqai.entity.Message;
import com.qqai.service.GroupService;
import com.qqai.service.ImChannelService;
import com.qqai.service.MediaDownloadService;
import com.qqai.service.MessageService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;

/**
 * 官方群事件 → 现有 messages/chat_groups 的最小落库。
 *
 * <p>官方没有 QQ 号：groupId=group_openid，userQq=member_openid；
 * 现有 QQ 绑定/群主 ACL 需要后续单独做 openid 绑定，不会自动命中。</p>
 */
@Service
public class OfficialMessageIngestService {

    private static final Logger log = LoggerFactory.getLogger(OfficialMessageIngestService.class);
    private static final ZoneId SHANGHAI = ZoneId.of("Asia/Shanghai");
    private static final com.fasterxml.jackson.databind.ObjectMapper MAPPER = new com.fasterxml.jackson.databind.ObjectMapper();

    private final ObjectProvider<MessageService> messageServiceProvider;
    private final ObjectProvider<GroupService> groupServiceProvider;
    private final ImChannelService channelService;
    private final OfficialReplyService replyService;
    private final MediaDownloadService mediaDownloadService;
    private final com.qqai.service.OfficialBindingService bindingService;

    public OfficialMessageIngestService(ObjectProvider<MessageService> messageServiceProvider,
                                        ObjectProvider<GroupService> groupServiceProvider,
                                        ImChannelService channelService,
                                        OfficialReplyService replyService,
                                        MediaDownloadService mediaDownloadService,
                                        com.qqai.service.OfficialBindingService bindingService) {
        this.messageServiceProvider = messageServiceProvider;
        this.groupServiceProvider = groupServiceProvider;
        this.channelService = channelService;
        this.replyService = replyService;
        this.mediaDownloadService = mediaDownloadService;
        this.bindingService = bindingService;
    }

    public void ingest(JsonNode d) { ingest(d, false); }

    public void ingest(JsonNode d, boolean replyToAt) {
        if (d == null || !d.isObject()) return;
        String messageId = d.path("id").asText("");
        String groupId = d.path("group_openid").asText("");
        if (messageId.isBlank() || groupId.isBlank()) {
            log.warn("官方群事件缺少 id/group_openid，跳过");
            return;
        }
        JsonNode author = d.path("author");
        if (author.path("bot").asBoolean(false)) return;
        String memberOpenid = author.path("member_openid").asText("");
        if (memberOpenid.isBlank()) memberOpenid = author.path("id").asText("");
        if (memberOpenid.isBlank()) return;

        MessageService messageService = messageServiceProvider.getObject();
        if (messageService.existsByMessageIdAndGroupId(messageId, groupId)) {
            log.debug("官方群消息已存在，跳过 id={} group={}", messageId, groupId);
            return;
        }

        String text = normalizeFaces(extractText(d).trim());
        JsonNode quote = extractQuote(d);
        java.util.regex.Matcher bindMatcher = java.util.regex.Pattern
                .compile("(?i)(?:绑定|bind)\\s*(\\d{6})").matcher(text);
        if (bindMatcher.find()) {
            java.util.Optional<Long> bound = bindingService.bind(bindMatcher.group(1), groupId, memberOpenid);
            replyService.sendTextAsync(groupId, bound.isPresent() ? "绑定成功，可以在网页查看该官方群。" : "绑定码无效或已过期。", messageId);
            return;
        }
        JsonNode attachments = d.path("attachments");
        java.util.List<String> mediaUrls = new java.util.ArrayList<>();
        java.util.List<String> mediaKinds = new java.util.ArrayList<>();
        java.util.List<String> mediaExts = new java.util.ArrayList<>();
        Message.MessageType type = Message.MessageType.TEXT;
        if (attachments.isArray()) {
            for (JsonNode attachment : attachments) {
                String ct = attachment.path("content_type").asText("");
                String kind = "file";
                String ext = ".bin";
                if (ct.startsWith("image/")) { kind = "image"; ext = "." + ct.substring(6); }
                else if (ct.startsWith("video/")) { kind = "video"; ext = "." + ct.substring(6); }
                else if ("voice".equals(ct)) { kind = "voice"; ext = ".wav"; }
                if (ext.length() > 8) ext = ".bin";
                String url = attachment.path("voice_wav_url").asText("");
                if (url.isBlank()) url = attachment.path("url").asText("");
                if (url.isBlank()) continue;
                if (mediaUrls.isEmpty()) {
                    if ("image".equals(kind)) type = Message.MessageType.IMAGE;
                    else if ("video".equals(kind)) type = Message.MessageType.VIDEO;
                    else if ("voice".equals(kind)) type = Message.MessageType.VOICE;
                    else type = Message.MessageType.FILE;
                }
                mediaUrls.add(url);
                mediaKinds.add(kind);
                mediaExts.add(ext);
            }
        }
        String content = text;
        if (!mediaUrls.isEmpty()) content = text.isBlank() ? String.join("\n", mediaUrls) : text + "\n" + String.join("\n", mediaUrls);

        String displayText = text.isBlank() ? (replyToAt ? "[@机器人]" : "") : text;
        Message message = new Message();
        message.setMessageId(messageId);
        message.setGroupId(groupId);
        String groupName = replyService.groupName(groupId);
        if (groupName == null || groupName.isBlank()) groupName = "官方群 " + shortId(groupId);
        message.setGroupName(groupName);
        message.setUserQq(memberOpenid);
        message.setUserNickname(author.path("username").asText(memberOpenid));
        message.setMessageType(type);
        JsonNode forward = extractForward(d, text);
        if (forward != null && !forward.isEmpty()) {
            message.setMessageType(Message.MessageType.FORWARD);
            message.setForwardContent(forward.toString());
        }
        message.setContent(content == null || content.isBlank() ? displayText : content);
        if (quote != null) {
            message.setReplyToNickname(quote.path("nickname").asText(""));
            message.setReplyToContent(quote.path("content").asText(""));
            if (forward == null || forward.isEmpty()) {
                message.setMessageType(Message.MessageType.REPLY);
            }
        }
        message.setSelfMessage(false);
        message.setSelfQq("official");
        message.setServerRecvMs(System.currentTimeMillis());
        Long raw = parseEpoch(d.path("timestamp").asText(""));
        if (raw != null) {
            message.setRawMsgTime(raw);
            message.setSendTime(LocalDateTime.ofInstant(Instant.ofEpochSecond(raw), SHANGHAI));
        } else {
            message.setSendTime(LocalDateTime.now());
        }

        try {
            GroupService groupService = groupServiceProvider.getObject();
            messageService.saveMessage(message);
            if (!mediaUrls.isEmpty()) {
                java.util.List<String> locals = new java.util.ArrayList<>();
                for (int i = 0; i < mediaUrls.size(); i++) {
                    String local = mediaDownloadService.downloadDirectUrlToLocal(
                            mediaUrls.get(i), groupId, mediaKinds.get(i), mediaExts.get(i));
                    if (local != null && !local.isBlank()) locals.add(local);
                }
                if (!locals.isEmpty()) {
                    message.setContent(text.isBlank() ? String.join("\n", locals) : text + "\n" + String.join("\n", locals));
                    messageService.saveMessage(message);
                }
            }
            groupService.saveOfficialGroupInfo(channelService.officialAppId().isBlank() ? "official" : channelService.officialAppId(),
                    groupId, groupName);
            bindingService.ensureActiveOwnerBinding(groupId);
            log.info("官方群消息已入库 id={} group={} member={} type={}", messageId, shortId(groupId), shortId(memberOpenid), type);
            if (replyToAt) replyService.replyAsync(groupId, memberOpenid, text, messageId);
        } catch (org.springframework.dao.DataIntegrityViolationException e) {
            log.debug("官方群消息唯一约束冲突，跳过 id={}", messageId);
        } catch (Exception e) {
            log.warn("官方群消息入库失败 id={} group={}: {}", messageId, shortId(groupId), e.getMessage());
        }
    }

    private String extractText(JsonNode d) {
        String direct = d.path("content").asText("");
        if (!direct.isBlank()) return cleanMentions(d, direct);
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

    private static String normalizeFaces(String text) {
        if (text == null) return "";
        return text.replaceAll("<faceType=(\\d+)[^>]*>", "[CQ:face,id=$1]");
    }

    private static JsonNode extractForward(JsonNode d, String text) {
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

    private static JsonNode extractQuote(JsonNode d) {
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

    private String cleanMentions(JsonNode d, String text) {
        String result = text;
        for (JsonNode m : d.path("mentions")) {
            String id = m.path("member_openid").asText(m.path("id").asText(""));
            if (id.isBlank()) continue;
            String username = m.path("username").asText("");
            String botName = channelService.officialBotName();
            if (botName == null || botName.isBlank()) botName = "机器人";
            String replacement = m.path("is_you").asBoolean(false)
                    ? "@" + botName
                    : (username.isBlank() ? "" : "@" + username);
            result = result.replace("<@" + id + ">", replacement)
                    .replace("<@!" + id + ">", replacement);
        }
        return result.replace("<@all>", "@全体成员").replaceAll("[ \t]+", " ").trim();
    }

    private static Long parseEpoch(String raw) {
        if (raw == null || raw.isBlank()) return null;
        try {
            return OffsetDateTime.parse(raw).toEpochSecond();
        } catch (Exception ignored) {
            try {
                return Instant.parse(raw).getEpochSecond();
            } catch (Exception ignored2) {
                return null;
            }
        }
    }

    private static String shortId(String id) {
        if (id == null) return "";
        return id.length() <= 8 ? id : id.substring(0, 8);
    }
}
