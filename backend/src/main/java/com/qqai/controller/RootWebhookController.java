package com.qqai.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.qqai.dto.common.ApiResponse;
import com.qqai.dto.webhook.MediaTaskPayload;
import com.qqai.dto.webhook.MessageParseResult;
import com.qqai.entity.Message;
import com.qqai.entity.UserQqBinding;
import com.qqai.repository.UserQqBindingRepository;
import com.qqai.service.GroupService;
import com.qqai.service.MessageParserService;
import com.qqai.service.MessageQueueService;
import com.qqai.service.MessageService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.beans.factory.annotation.Autowired;
import jakarta.annotation.PostConstruct;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

/**
 * 根路径 Webhook 控制器 - 接收QQ消息 (NapCat 默认上报到根路径)
 */
@RestController
public class RootWebhookController {

    private static final Logger log = LoggerFactory.getLogger(RootWebhookController.class);

    @Autowired
    private MessageService messageService;

    @Autowired
    private GroupService groupService;

    @Autowired
    private MessageParserService messageParserService;

    @Autowired
    private MessageQueueService messageQueueService;

    @Autowired
    private UserQqBindingRepository userQqBindingRepository;

    @Value("${im.onebot.webhook-token:${napcat.webhook-token:}}")
    private String webhookToken;

    @Autowired
    private com.qqai.service.ConfigService configService;

    @Autowired
    private com.qqai.websocket.FrontendMessageWebSocketHandler frontendWebSocketHandler;

    @Autowired
    private com.qqai.service.MediaDownloadService mediaDownloadService;

    @Autowired
    private com.qqai.service.MessageReactionService reactionService;

    /** QQ 私聊 AI 自动回复（个人私信） */
    @Autowired
    private com.qqai.service.PrivateMessageReplyService privateMessageReplyService;

    /** QQ 群聊 AI 自动回复（群内 @机器人 触发，默认关闭） */
    @Autowired
    private com.qqai.service.GroupMessageReplyService groupMessageReplyService;

    /**
     * 处理 notice 事件。目前只接 `group_recall`（撤回）。
     * 官方机器人没有撤回事件，走不到这里；NapCat / SnowLuma 共用 OneBot 形状。
     */
    private void handleNotice(ObjectNode json, String selfIdHeader) {
        String noticeType = json.path("notice_type").asText("");
        if ("notify".equals(noticeType) && "poke".equals(json.path("sub_type").asText(""))) {
            String groupId = json.path("group_id").asText("");
            if (!groupId.isBlank()) {
                try {
                    java.util.Map<String, Object> event = new java.util.LinkedHashMap<>();
                    event.put("type", "message_poke");
                    event.put("selfQq", json.path("self_id").asText(resolveSelfQq(null, selfIdHeader)));
                    event.put("groupId", groupId);
                    event.put("fromQq", json.path("user_id").asText(""));
                    event.put("targetQq", json.path("target_id").asText(""));
                    frontendWebSocketHandler.broadcastToGroup(groupId, objectMapper.writeValueAsString(event));
                } catch (Exception e) {
                    log.warn("广播戳一戳失败: {}", e.getMessage());
                }
            }
            return;
        }
        if ("group_msg_emoji_like".equals(noticeType)) {
            handleEmojiLikeNotice(json);
            return;
        }
        if (!"group_recall".equals(noticeType)) {
            return;
        }
        String groupId = json.path("group_id").asText("");
        String messageId = json.path("message_id").asText("");
        if (groupId.isBlank() || messageId.isBlank()) {
            log.debug("group_recall 缺少 group_id/message_id，已忽略");
            return;
        }
        messageService.markRecalled(groupId, messageId).ifPresent(m -> {
            ObjectNode event = objectMapper.createObjectNode();
            event.put("type", "message_recalled");
            event.put("groupId", groupId);
            event.put("selfQq", m.getSelfQq());
            event.put("messageId", messageId);
            frontendWebSocketHandler.broadcastToGroup(groupId, event.toString());
        });
    }

    @PostConstruct
    void applyWebhookOverride() {
        String token = configService.getEffectiveValue("im.onebot.webhook-token");
        if (!token.isBlank()) webhookToken = token;
    }

    @Value("${napcat.self-qq:}")
    private String selfQq;

    /** 媒体事件抓包开关(排查媒体链路用,默认关闭以避免日志泄漏聊天内容) */
    @Value("${app.debug.log-media-payload:false}")
    private boolean logMediaPayload;

    private static final ZoneId ZONE_SHANGHAI = ZoneId.of("Asia/Shanghai");

    private final ObjectMapper objectMapper = new ObjectMapper();

    /**
     * 接收 NapCat 的消息推送 - 根路径
     */
    @PostMapping("/")
    public ResponseEntity<?> receiveMessageRoot(
            @RequestBody String payload,
            @RequestHeader(value = "Authorization", required = false) String authHeader,
            @RequestHeader(value = "X-Token", required = false) String xToken,
            @RequestHeader(value = "X-OneBot-Token", required = false) String xOneBotToken,
            @RequestHeader(value = "X-Self-ID", required = false) String selfId,
            @RequestHeader(value = "X-Signature", required = false) String signature,
            @RequestParam(value = "access_token", required = false) String accessToken) {

        // 日志脱敏:不打印原始消息内容与认证头,仅记录长度
        int payloadLen = payload != null ? payload.length() : 0;
        log.info("【根路径】收到NapCat消息, payload长度={}", payloadLen);
        // 媒体事件抓包(默认关闭,排查媒体链路时用 app.debug.log-media-payload=true 打开)
        if (logMediaPayload && payload != null
                && (payload.contains("\"video\"") || payload.contains("videoElement")
                    || payload.contains("\"image\"") || payload.contains("picElement"))) {
            log.info("【媒体抓包】完整载荷: {}", payload.length() > 4000 ? payload.substring(0, 4000) : payload);
        }
        long webhookStartMs = System.currentTimeMillis();

        // 验证 Webhook Token（支持多种头格式和URL参数）。
        // fail closed:未配置 token 时直接拒绝,防止无认证的消息注入。
        if (webhookToken == null || webhookToken.isEmpty()) {
            log.error("【安全】napcat.webhook-token 未配置,拒绝接收消息。");
            return ResponseEntity.status(503)
                    .body(Map.of("error", "ServiceUnavailable", "message", "Webhook token not configured"));
        }
        boolean valid = false;
        if (authHeader != null) {
            valid = authHeader.equals("Bearer " + webhookToken) || authHeader.equals(webhookToken);
        }
        if (!valid && xToken != null) {
            valid = xToken.equals(webhookToken);
        }
        if (!valid && xOneBotToken != null) {
            valid = xOneBotToken.equals(webhookToken);
        }
        if (!valid && signature != null) {
            // SnowLuma 等实现用 HMAC-SHA1 签请求体，而不是 Bearer token
            valid = com.qqai.common.OneBotSignature.verify(webhookToken, payload, signature);
            if (valid) {
                log.debug("Webhook 通过 X-Signature 校验");
            }
        }
        if (!valid && accessToken != null) {
            valid = accessToken.equals(webhookToken);
        }
        if (!valid) {
            log.error("【安全】Webhook Token 验证失败，拒绝接收消息。");
            return ResponseEntity.status(401)
                    .body(Map.of("error", "Unauthorized", "message", "Webhook token validation failed"));
        }

        try {
            ObjectNode json = (ObjectNode) objectMapper.readTree(payload);
            String postType = json.has("post_type") ? json.get("post_type").asText() : null;

            // 撤回等通知事件
            if ("notice".equals(postType)) {
                handleNotice(json, selfId);
                return okResponse();
            }

            // 处理消息事件和发送的消息事件
            boolean isSentMessage = "message_sent".equals(postType);
            if (!"message".equals(postType) && !isSentMessage) {
                return okResponse();
            }

            String messageType = json.has("message_type") ? json.get("message_type").asText() : null;

            // 私聊：仍然入库，用 private_<对方QQ> 作为会话 id
            if ("private".equals(messageType)) {
                handlePrivateMessage(json, postType);
                return okResponse();
            }

            // 只处理群聊消息
            if (!"group".equals(messageType)) {
                return okResponse();
            }

            // 获取登录账号的QQ号（self_id）
            Long selfIdLong = json.has("self_id") ? json.get("self_id").asLong() : null;
            if (selfIdLong == null && selfId != null && !selfId.isEmpty()) {
                try {
                    selfIdLong = Long.parseLong(selfId);
                } catch (NumberFormatException e) {
                    // ignore
                }
            }

            // 调用轻量解析服务（不执行媒体下载/转码，仅收集媒体任务）
            MessageParseResult parsed = messageParserService.parseLightweight(json);

            if (parsed.getGroupId() == null || parsed.getUserId() == null) {
                log.warn("消息缺少必要字段: groupId={}, userId={}", parsed.getGroupId(), parsed.getUserId());
                return ResponseEntity.badRequest().body("Missing required fields");
            }

            String finalMessageId = parsed.getMessageId() != null ? String.valueOf(parsed.getMessageId()) : null;
            String groupIdStr = String.valueOf(parsed.getGroupId());
            if (finalMessageId != null && messageService.existsByMessageIdAndGroupId(finalMessageId, groupIdStr)) {
                log.debug("消息已存在，跳过: messageId={}, groupId={}", finalMessageId, groupIdStr);
                Map<String, Object> okResult = new HashMap<>();
                okResult.put("status", "ok");
                okResult.put("duplicate", true);
                return ResponseEntity.ok(okResult);
            }

            String nickname = parsed.getNickname() != null && !parsed.getNickname().isEmpty()
                    ? parsed.getNickname() : String.valueOf(parsed.getUserId());
            String groupName = parsed.getGroupName() != null && !parsed.getGroupName().isEmpty()
                    ? parsed.getGroupName() : String.valueOf(parsed.getGroupId());

            // 判断是否是登录账号发送的消息
            String currentSelfQq = resolveSelfQq(selfIdLong, selfId);
            boolean isSelfMessage = currentSelfQq != null && currentSelfQq.equals(String.valueOf(parsed.getUserId()));

            if (isSelfMessage) {
                log.info("【登录账号】发送群聊消息: 群{}({}) 用户{}({})",
                        parsed.getGroupId(), groupName, parsed.getUserId(), nickname);
            } else {
                log.info("【其他成员】收到群聊消息: 群{}({}) 用户{}({})",
                        parsed.getGroupId(), groupName, parsed.getUserId(), nickname);
            }

            // 创建消息实体
            Message message = buildMessage(parsed, finalMessageId, nickname, groupName, isSelfMessage, currentSelfQq);

            // 若含媒体任务，标记 mediaPending=true（前端显示占位符，消费者完成后回填并推送 message_update）
            boolean hasMediaTasks = parsed.getMediaTasks() != null && !parsed.getMediaTasks().isEmpty();
            message.setMediaPending(hasMediaTasks);

            // 保存到数据库
            Message savedMessage;
            try {
                savedMessage = messageService.saveMessage(message);
            } catch (DataIntegrityViolationException e) {
                log.debug("消息已存在（数据库唯一约束冲突）: messageId={}", finalMessageId);
                return ResponseEntity.ok(ApiResponse.success("消息已存在"));
            }
            log.info("消息已保存到数据库, ID: {}, 类型: {}, mediaPending={}, {}",
                    savedMessage.getId(), parsed.getMsgType(), hasMediaTasks,
                    isSelfMessage ? "登录账号发送" : "其他成员发送");

            // 投递媒体任务到 RabbitMQ（图片/视频 → media.download，语音 → voice.transcode）
            if (hasMediaTasks) {
                int delivered = 0;
                for (MediaTaskPayload task : parsed.getMediaTasks()) {
                    task.setMessageId(savedMessage.getId());
                    try {
                        if ("voice".equals(task.getMediaType())) {
                            messageQueueService.sendVoiceTranscode(task);
                        } else {
                            messageQueueService.sendMediaDownload(task);
                        }
                        delivered++;
                    } catch (Exception e) {
                        // 单条投递失败不能阻断其它任务/群信息保存；遗留的 mediaPending 由补偿任务重新入队
                        log.error("投递媒体任务失败（待补偿）: dbId={}, mediaType={}, err={}",
                                savedMessage.getId(), task.getMediaType(), e.toString());
                    }
                }
                log.info("已投递 {}/{} 个媒体任务, dbId={}", delivered, parsed.getMediaTasks().size(), savedMessage.getId());
            }

            // 群聊 AI 自动回复：仅当消息 @ 登录账号时触发（开关与群/人白黑名单在后台「AI 回复」页）
            if (!isSelfMessage && currentSelfQq != null && currentSelfQq.matches("\\d+")
                    && savedMessage.getContent() != null
                    && savedMessage.getContent().contains("[CQ:at,qq=" + currentSelfQq + "]")) {
                String aiText = savedMessage.getContent()
                        .replaceAll("\\[CQ:[^\\]]+]", " ")
                        .replaceAll("\\s+", " ").trim();
                if (!aiText.isEmpty()) {
                    try {
                        groupMessageReplyService.replyAsync(groupIdStr, currentSelfQq, String.valueOf(parsed.getUserId()),
                                nickname, aiText);
                    } catch (Exception e) {
                        log.debug("投递群聊 AI 回复失败: {}", e.getMessage());
                    }
                }
            }

            // 保存群聊信息
            String ownerQq = isSelfMessage ? String.valueOf(parsed.getUserId())
                    : (currentSelfQq != null ? currentSelfQq : String.valueOf(parsed.getUserId()));
            groupService.saveGroupInfo(ownerQq, String.valueOf(parsed.getGroupId()), groupName);

            log.info("Webhook 处理完成, 耗时: {}ms", System.currentTimeMillis() - webhookStartMs);
            Map<String, Object> okResult = new HashMap<>();
            okResult.put("status", "ok");
            okResult.put("id", savedMessage.getId());
            return ResponseEntity.ok(okResult);

        } catch (Exception e) {
            log.error("处理消息时出错, 耗时: {}ms, 错误: {}", System.currentTimeMillis() - webhookStartMs, e.getMessage(), e);
            return ResponseEntity.internalServerError().body("Error: " + e.getMessage());
        }
    }

    /**
     * 私聊消息入库：会话 id = {@code private_<对方QQ>}，群名存对方昵称。
     * 入站/自己发送都走这里（SnowLuma 的 message_sent 会回传）。
     * 媒体暂只保留文本占位，图片/语音下载与群聊一致留待后续。
     */
    private void handlePrivateMessage(ObjectNode json, String postType) {
        String peer = json.path("user_id").asText("");
        String selfQq = json.path("self_id").asText("");
        if (peer.isBlank() || selfQq.isBlank()) {
            log.debug("私聊消息缺少 user_id/self_id，已忽略");
            return;
        }
        String gid = "private_" + peer;
        String nickname = json.path("sender").path("nickname").asText("");
        if (nickname.isBlank()) nickname = peer;
        boolean isSelf = "message_sent".equals(postType);

        String content = privateContent(json);
        Message.MessageType msgType = Message.MessageType.TEXT;

        // 私聊媒体：与群聊共用同一个下载/转码服务（同步下载，失败退回占位）
        String imageUrl = privateMediaUrl(json, "image");
        String voiceUrl = privateMediaUrl(json, "record");
        if (imageUrl != null) {
            String local = mediaDownloadService.downloadDirectUrlToLocal(imageUrl, gid, "image", "jpg");
            if (local != null) {
                content = local;
                msgType = Message.MessageType.IMAGE;
            } else {
                content = "[图片]";
            }
        } else if (voiceUrl != null) {
            String local = mediaDownloadService.downloadDirectUrlToLocal(voiceUrl, gid, "voice", "amr");
            String mp3 = local == null ? null : mediaDownloadService.convertVoiceToMp3OnDemand(local);
            if (mp3 != null) {
                content = mp3;
                msgType = Message.MessageType.VOICE;
            } else {
                content = "[语音]";
            }
        }
        if (content.isBlank()) content = "[空消息]";

        Message m = new Message();
        String mid = json.path("message_id").asText("");
        m.setMessageId(mid.isBlank() ? String.valueOf(System.currentTimeMillis()) : mid);
        m.setGroupId(gid);
        m.setGroupName(nickname);
        m.setUserQq(isSelf ? selfQq : peer);
        m.setUserNickname(isSelf ? "我" : nickname);
        m.setSelfQq(selfQq);
        m.setSelfMessage(isSelf);
        m.setContent(content);
        m.setMessageType(msgType);
        long ts = json.path("time").asLong(0);
        if (ts > 0) {
            m.setRawMsgTime(ts);
            m.setSendTime(java.time.LocalDateTime.ofEpochSecond(ts, 0, java.time.ZoneOffset.ofHours(8)));
        }
        m.setServerRecvMs(System.currentTimeMillis());
        try {
            messageService.saveMessage(m);
        } catch (DataIntegrityViolationException e) {
            return;
        }
        // 对方发来的私聊文本 → 异步生成 AI 回复（自己发送的回传消息不触发，避免自问自答）
        if (!isSelf && msgType == Message.MessageType.TEXT && !content.isBlank()) {
            try {
                privateMessageReplyService.replyAsync(peer, gid, selfQq, content);
            } catch (Exception e) {
                log.debug("投递私聊 AI 回复失败: {}", e.getMessage());
            }
        }
        try {
            groupService.saveGroupInfo(selfQq, gid, nickname);
            groupService.findByGroupIdAndOwnerQq(gid, selfQq).ifPresent(g -> {
                g.setAvatar("https://q.qlogo.cn/headimg_dl?dst_uin=" + peer + "&spec=100");
                groupService.save(g);
            });
        } catch (Exception e) {
            log.debug("保存私聊会话信息失败: {}", e.getMessage());
        }
    }

    /**
     * 入站表情回应：OneBot 扩展 notice `group_msg_emoji_like`。
     * 只给聚合数量（不知道具体是谁），所以按 emoji 覆盖计数。
     */
    private void handleEmojiLikeNotice(ObjectNode json) {
        String groupId = json.path("group_id").asText("");
        String messageId = json.path("message_id").asText("");
        if (groupId.isBlank() || messageId.isBlank()) return;
        java.util.Optional<Message> found = messageService.findByGroupIdAndMessageId(groupId, messageId);
        if (found.isEmpty()) {
            log.debug("表情回应指向未知消息 groupId={} messageId={}", groupId, messageId);
            return;
        }
        Message m = found.get();
        boolean touched = false;
        com.fasterxml.jackson.databind.JsonNode likes = json.path("likes");
        if (likes.isArray()) {
            for (com.fasterxml.jackson.databind.JsonNode like : likes) {
                String emojiId = like.path("emoji_id").asText(like.path("emojiId").asText(""));
                int count = like.path("count").asInt(1);
                if (!emojiId.isBlank()) {
                    reactionService.applyInboundCount(m.getId(), emojiId, count);
                    touched = true;
                }
            }
        } else if (!json.path("emoji_id").asText("").isBlank()) {
            reactionService.applyInboundCount(m.getId(), json.path("emoji_id").asText(""),
                    json.path("count").asInt(1));
            touched = true;
        }
        if (!touched) return;
        try {
            java.util.Map<String, Object> event = new java.util.LinkedHashMap<>();
            event.put("type", "message_reaction");
            event.put("selfQq", m.getSelfQq());
            event.put("groupId", groupId);
            event.put("messageDbId", m.getId());
            event.put("reactions", reactionService.summary(m.getId()));
            frontendWebSocketHandler.broadcastToGroup(groupId, objectMapper.writeValueAsString(event));
        } catch (Exception e) {
            log.warn("广播入站表情回应失败: {}", e.getMessage());
        }
    }

    /** 取私聊消息里第一张图片 / 第一条语音的 URL（优先 url，其次 file）。 */
    private String privateMediaUrl(ObjectNode json, String segType) {
        com.fasterxml.jackson.databind.JsonNode msg = json.path("message");
        if (!msg.isArray()) return null;
        for (com.fasterxml.jackson.databind.JsonNode seg : msg) {
            if (!segType.equals(seg.path("type").asText(""))) continue;
            com.fasterxml.jackson.databind.JsonNode data = seg.path("data");
            String url = data.path("url").asText("");
            if (url.isBlank()) url = data.path("file").asText("");
            if (!url.isBlank() && (url.startsWith("http://") || url.startsWith("https://"))) {
                return url;
            }
        }
        return null;
    }

    /** 把 OneBot 私聊消息转成项目既有 CQ 文本（媒体由调用方另行下载）。 */
    private String privateContent(ObjectNode json) {
        String raw = json.path("raw_message").asText("");
        if (!raw.isBlank()) return raw.trim();
        com.fasterxml.jackson.databind.JsonNode msg = json.path("message");
        if (msg.isTextual()) return msg.asText().trim();
        if (!msg.isArray()) return "";
        StringBuilder sb = new StringBuilder();
        for (com.fasterxml.jackson.databind.JsonNode seg : msg) {
            String type = seg.path("type").asText("");
            com.fasterxml.jackson.databind.JsonNode data = seg.path("data");
            switch (type) {
                case "text" -> sb.append(data.path("text").asText(""));
                case "face" -> sb.append("[CQ:face,id=").append(data.path("id").asText("0")).append("]");
                case "at" -> sb.append("@").append(data.path("qq").asText(""));
                case "image" -> sb.append("[图片]");
                case "record" -> sb.append("[语音]");
                case "video" -> sb.append("[视频]");
                case "file" -> sb.append("[文件]");
                default -> { }
            }
        }
        return sb.toString().trim();
    }

    private String resolveSelfQq(Long selfIdLong, String selfIdHeader) {
        if (selfIdLong != null) {
            return String.valueOf(selfIdLong);
        }
        if (selfIdHeader != null && !selfIdHeader.isEmpty()) {
            return selfIdHeader;
        }
        if (selfQq != null && !selfQq.isEmpty()) {
            return selfQq;
        }
        return null;
    }

    private Message buildMessage(MessageParseResult parsed, String finalMessageId,
                                  String nickname, String groupName,
                                  boolean isSelfMessage, String currentSelfQq) {
        Message message = new Message();
        message.setMessageId(finalMessageId != null ? finalMessageId : String.valueOf(System.currentTimeMillis()));
        message.setGroupId(String.valueOf(parsed.getGroupId()));
        message.setGroupName(groupName);
        message.setUserQq(String.valueOf(parsed.getUserId()));
        message.setUserNickname(nickname);
        message.setMessageType(parsed.getMsgType());
        message.setContent(parsed.getRawMessage() != null ? parsed.getRawMessage() : "");
        message.setReplyToMessageId(parsed.getReplyToMessageId());
        message.setReplyToNickname(parsed.getReplyToNickname());
        message.setReplyToContent(parsed.getReplyToContent());
        message.setForwardContent(parsed.getForwardContent());
        message.setMiniAppContent(parsed.getMiniAppContent());
        message.setRawMsgTime(parsed.getRawMsgTime());
        message.setMsgSeq(parsed.getMsgSeq());
        message.setServerRecvMs(System.currentTimeMillis());
        message.setSendTime(parsed.getRawMsgTime() != null
                ? LocalDateTime.ofInstant(Instant.ofEpochSecond(parsed.getRawMsgTime()), ZONE_SHANGHAI)
                : LocalDateTime.now());
        message.setSelfMessage(isSelfMessage);
        message.setSelfQq(currentSelfQq);
        
        Long userId = resolveUserIdByQq(String.valueOf(parsed.getUserId()));
        message.setUserId(userId);
        
        return message;
    }
    
    private Long resolveUserIdByQq(String qqNumber) {
        if (qqNumber == null || qqNumber.isEmpty()) {
            return null;
        }
        try {
            Optional<UserQqBinding> binding = userQqBindingRepository.findByQqNumber(qqNumber);
            return binding.map(UserQqBinding::getUserId).orElse(null);
        } catch (org.springframework.dao.IncorrectResultSizeDataAccessException e) {
            // 同一个 QQ 被绑定到多个用户（重复绑定 / 历史脏数据）时，findByQqNumber 会抛
            // "Query did not return a unique result"，原来会让整条 webhook 500、消息丢失。
            // 这里退化为取「启用绑定」中的第一条，保证消息照常入库。
            List<UserQqBinding> actives = userQqBindingRepository.findByQqNumberAndActiveTrue(qqNumber);
            if (!actives.isEmpty()) {
                log.warn("QQ {} 存在重复绑定（启用 {} 条），取 user_id={} 作为归属用户，建议在个人中心清理重复绑定",
                        qqNumber, actives.size(), actives.get(0).getUserId());
                return actives.get(0).getUserId();
            }
            log.warn("QQ {} 存在重复绑定且没有启用记录，跳过 userId 解析（消息仍会入库）", qqNumber);
            return null;
        }
    }

    private ResponseEntity<Map<String, Object>> okResponse() {
        Map<String, Object> okResult = new HashMap<>();
        okResult.put("status", "ok");
        return ResponseEntity.ok(okResult);
    }
}
