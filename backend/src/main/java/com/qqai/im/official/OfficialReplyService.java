package com.qqai.im.official;

import com.qqai.capability.chat.ChatProvider;
import com.qqai.capability.chat.ChatReply;
import com.qqai.capability.chat.ChatRequest;
import com.qqai.capability.chat.ChatPurpose;
import com.qqai.service.UserOfficialBotService;
import com.qqai.service.MessageService;
import com.qqai.entity.Message;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.concurrent.CompletableFuture;

/** 官方群 @ 消息 → AstrBot → 官方被动回复。 */
@Service
public class OfficialReplyService {

    private static final Logger log = LoggerFactory.getLogger(OfficialReplyService.class);
    private static final int MAX_REPLY = 1800;

    private final ChatProvider chatProvider;
    private final UserOfficialBotService userBots;
    private final ObjectProvider<OfficialBotGateway> gatewayProvider;
    private final ObjectProvider<MessageService> messageServiceProvider;
    private final OfficialReplySequencer sequencer;
    private final OfficialBotIdentity identity;

    public OfficialReplyService(ChatProvider chatProvider, UserOfficialBotService userBots,
                                ObjectProvider<OfficialBotGateway> gatewayProvider,
                                ObjectProvider<MessageService> messageServiceProvider,
                                OfficialReplySequencer sequencer,
                                OfficialBotIdentity identity) {
        this.chatProvider = chatProvider;
        this.userBots = userBots;
        this.gatewayProvider = gatewayProvider;
        this.messageServiceProvider = messageServiceProvider;
        this.sequencer = sequencer;
        this.identity = identity;
    }

    public void replyAsync(String groupOpenid, String memberOpenid, String rawText, String sourceMessageId) {
        String text = stripMention(rawText);
        if (text.isBlank()) text = "你好";
        final String prompt = text;
        CompletableFuture.runAsync(() -> {
            try {
                Long owner = userBots.active().map(b -> b.getUserId()).orElse(null);
                ChatReply reply = chatProvider.chat(new ChatRequest(
                        owner,
                        "qqai-official-" + groupOpenid,
                        prompt,
                        List.of(),
                        null, null, null,
                        memberOpenid,
                        null,
                        ChatPurpose.CHAT));
                String out = reply == null ? "" : reply.text();
                if (out == null || out.isBlank()) return;
                if (out.length() > MAX_REPLY) out = out.substring(0, MAX_REPLY);
                OfficialBotGateway gateway = gatewayProvider.getObject();
                // msg_seq 必须每次递增：固定 1 会让重试/TTS 之后的回复命中官方去重（40054005）
                int seq = sequencer.next(groupOpenid, sourceMessageId);
                boolean sent = gateway.sendGroupMessage(groupOpenid, out, sourceMessageId, seq);
                if (sent) saveReplyMessage(groupOpenid, out, sourceMessageId);
                log.info("官方群回复完成 group={} member={} sent={} len={}",
                        shortId(groupOpenid), shortId(memberOpenid), sent, out.length());
            } catch (Exception e) {
                log.warn("官方群 AI 回复失败 group={}: {}", shortId(groupOpenid), e.getMessage());
            }
        });
    }

    private void saveReplyMessage(String groupOpenid, String text, String sourceMessageId) {
        try {
            Message msg = new Message();
            // 同一源消息可能被回复多次（重试/多事件），ID 必须每次唯一，
            // 否则会被 (群,消息ID) 去重逻辑当成重复而丢掉网页里的回复
            String base = sourceMessageId == null || sourceMessageId.isBlank()
                    ? String.valueOf(System.currentTimeMillis())
                    : sourceMessageId;
            String id = "official-reply-" + base + "-" + java.util.UUID.randomUUID().toString().substring(0, 8);
            if (id.length() > 250) id = id.substring(0, 250);
            msg.setMessageId(id);
            msg.setGroupId(groupOpenid);
            msg.setGroupName(groupName(groupOpenid));
            msg.setUserQq("official-bot");
            // 用 QQ 平台真实昵称，避免改名后网页仍显示旧名字
            msg.setUserNickname(identity.displayName("官方机器人"));
            msg.setMessageType(Message.MessageType.TEXT);
            msg.setContent(text);
            msg.setSelfMessage(true);
            msg.setSelfQq("official");
            msg.setSendTime(java.time.LocalDateTime.now());
            msg.setServerRecvMs(System.currentTimeMillis());
            messageServiceProvider.getObject().saveMessage(msg);
        } catch (Exception e) {
            log.warn("官方群回复入库失败 group={}: {}", shortId(groupOpenid), e.getMessage());
        }
    }

    public void sendTextAsync(String groupOpenid, String text, String sourceMessageId) {
        if (text == null || text.isBlank()) return;
        CompletableFuture.runAsync(() -> {
            try {
                int seq = sequencer.next(groupOpenid, sourceMessageId);
                gatewayProvider.getObject().sendGroupMessage(groupOpenid, text, sourceMessageId, seq);
            } catch (Exception e) {
                log.warn("官方群文本回复失败 group={}: {}", shortId(groupOpenid), e.getMessage());
            }
        });
    }

    public String groupName(String groupOpenid) {
        try {
            return gatewayProvider.getObject().groupName(groupOpenid);
        } catch (Exception e) {
            return "";
        }
    }

    static String stripMention(String raw) {
        if (raw == null) return "";
        String text = raw.replaceAll("(?s)<@!?[0-9A-Za-z_-]+>", " ");
        text = text.replaceAll("^\\s*@\\S+\\s*", "");
        return text.replaceAll("[ \t]+", " ").trim();
    }

    private static String shortId(String id) {
        if (id == null) return "";
        return id.length() <= 8 ? id : id.substring(0, 8);
    }
}
