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
    private final OfficialBotIdentity identity;

    public OfficialMessageIngestService(ObjectProvider<MessageService> messageServiceProvider,
                                        ObjectProvider<GroupService> groupServiceProvider,
                                        ImChannelService channelService,
                                        OfficialReplyService replyService,
                                        MediaDownloadService mediaDownloadService,
                                        com.qqai.service.OfficialBindingService bindingService,
                                        OfficialBotIdentity identity) {
        this.messageServiceProvider = messageServiceProvider;
        this.groupServiceProvider = groupServiceProvider;
        this.channelService = channelService;
        this.replyService = replyService;
        this.mediaDownloadService = mediaDownloadService;
        this.bindingService = bindingService;
        this.identity = identity;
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

        // 展示名优先用 QQ 平台真实昵称（READY 下发），否则改名后网页仍显示旧名字
        String botDisplayName = identity.displayName(channelService.officialBotName());
        String text = OfficialMessageNormalizer.normalizeFaces(
                OfficialMessageNormalizer.extractText(d, botDisplayName).trim());
        JsonNode quote = OfficialMessageNormalizer.extractQuote(d);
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
        String nickname = author.path("username").asText("");
        // 官方不保证下发昵称；不要拿 member_openid 当昵称显示给用户
        message.setUserNickname(nickname.isBlank() ? "群成员" : nickname);
        message.setMessageType(type);
        JsonNode forward = OfficialMessageNormalizer.extractForward(d, text);
        if (forward != null && !forward.isEmpty()) {
            message.setMessageType(Message.MessageType.FORWARD);
            message.setForwardContent(forward.toString());
        }
        message.setContent(content == null || content.isBlank() ? displayText : content);
        if (quote != null) {
            message.setReplyToNickname(quote.path("nickname").asText(""));
            message.setReplyToContent(quote.path("content").asText(""));
            // 带附件的引用消息仍是图片/语音/视频消息，不能降级成纯 REPLY，否则媒体渲染丢失
            if ((forward == null || forward.isEmpty()) && mediaUrls.isEmpty()) {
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
                // 逐个下载；失败项保留官方远端 URL，不能因为部分失败就把其余附件从内容里抹掉
                java.util.List<String> resolved = new java.util.ArrayList<>(mediaUrls.size());
                boolean anyLocal = false;
                for (int i = 0; i < mediaUrls.size(); i++) {
                    String local = null;
                    try {
                        local = mediaDownloadService.downloadDirectUrlToLocal(
                                mediaUrls.get(i), groupId, mediaKinds.get(i), mediaExts.get(i));
                    } catch (Exception downloadError) {
                        log.warn("官方附件下载异常 group={} kind={}: {}", shortId(groupId),
                                mediaKinds.get(i), downloadError.getMessage());
                    }
                    if (local != null && !local.isBlank()) {
                        resolved.add(local);
                        anyLocal = true;
                    } else {
                        resolved.add(mediaUrls.get(i));
                    }
                }
                if (anyLocal) {
                    String mediaBlock = String.join("\n", resolved);
                    message.setContent(text.isBlank() ? mediaBlock : text + "\n" + mediaBlock);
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
