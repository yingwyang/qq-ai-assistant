package com.qqai.im.official;

import com.fasterxml.jackson.databind.JsonNode;
import com.qqai.capability.chat.ChatProvider;
import com.qqai.capability.chat.ChatPurpose;
import com.qqai.capability.chat.ChatRequest;
import com.qqai.common.RateLimiterService;
import com.qqai.exception.BizException;
import com.qqai.service.UserOfficialBotService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;
import java.util.concurrent.Executor;

import static com.qqai.im.official.OfficialDirectContent.*;

@Service
class OfficialDirectService {
    private static final Logger log = LoggerFactory.getLogger(OfficialDirectService.class);
    private static final long WINDOW_MS = 3_600_000L;
    private final OfficialDialogRepository dialogs;
    private final OfficialDirectMessageRepository messages;
    private final UserOfficialBotService bots;
    private final OfficialBotGateway gateway;
    private final OfficialReplySequencer sequencer;
    private final OfficialDirectContent content;
    private final ChatProvider chat;
    private final RateLimiterService limiter;
    private final Executor executor;

    OfficialDirectService(OfficialDialogRepository dialogs, OfficialDirectMessageRepository messages,
                          UserOfficialBotService bots, OfficialBotGateway gateway, OfficialReplySequencer sequencer,
                          OfficialDirectContent content, ChatProvider chat, RateLimiterService limiter,
                          @Qualifier("messageTaskExecutor") Executor executor) {
        this.dialogs = dialogs;
        this.messages = messages;
        this.bots = bots;
        this.gateway = gateway;
        this.sequencer = sequencer;
        this.content = content;
        this.chat = chat;
        this.limiter = limiter;
        this.executor = executor;
    }

    record Contact(long id, String peer, boolean autoReply, long lastActivity) {}
    record Inbox(String appId, String name, boolean online, boolean card, long total, List<Contact> contacts) {}
    record Item(long id, boolean outbound, String text, long createdMs, JsonNode attachments) {}
    record History(List<Item> items, boolean more, long replyUntil) {}

    private String activeApp(Long owner) {
        return bots.active().filter(bot -> owner != null && owner.equals(bot.getUserId()))
                .orElseThrow(() -> new BizException(403, "仅当前机器人所有者可使用私聊")).getAppId();
    }

    private OfficialDialog require(Long owner, long id) {
        return dialogs.findByIdAndOwnerIdAndAppId(id, owner, activeApp(owner))
                .orElseThrow(() -> new BizException(404, "没有此会话"));
    }

    Inbox inbox(Long owner, int page) {
        String app = activeApp(owner);
        var result = dialogs.findByOwnerIdAndAppIdOrderByLastActivityDescIdDesc(owner, app,
                PageRequest.of(Math.max(0, page), 20));
        boolean online = gateway.connected(owner, app);
        return new Inbox(app, online ? gateway.botName() : "", online, content.hasCard(), result.getTotalElements(),
                result.stream().map(d -> new Contact(d.id, d.peer, d.autoReply, d.lastActivity)).toList());
    }

    History history(Long owner, long id, Long before) {
        var dialog = require(owner, id);
        var rows = messages.findByDialogIdAndIdLessThanOrderByIdDesc(dialog.id, before == null ? Long.MAX_VALUE : before,
                PageRequest.of(0, 51));
        var source = latest(dialog);
        return new History(rows.stream().limit(50).map(m -> new Item(m.id, m.outbound, m.content, m.createdMs,
                content.read(m.attachments))).toList(), rows.size() > 50, source == null ? 0 : source.createdMs + WINDOW_MS);
    }

    void setAutoReply(Long owner, long id, boolean enabled) {
        dialogs.setAutoReply(require(owner, id).id, enabled);
    }

    void receive(Long owner, String app, JsonNode event) {
        if (!gateway.connected(owner, app) || !activeApp(owner).equals(app)) return;
        String peer = event.path("author").path("user_openid").asText("");
        if (peer.isBlank()) peer = event.path("author").path("id").asText("");
        String remote = event.path("id").asText("");
        if (!peer.matches("[A-Za-z0-9_-]{1,128}") || remote.isBlank() || remote.length() > 255) return;
        long time = timestamp(event.path("timestamp").asText(""));
        var dialog = findOrCreate(owner, app, peer, time);
        if (messages.existsByDialogIdAndOutboundAndRemoteId(dialog.id, false, remote)) return;
        var source = new OfficialDirectMessage(dialog.id, remote, false, limit(event.path("content").asText(""), 12000),
                content.attachments(event), time);
        try {
            messages.saveAndFlush(source);
        } catch (DataIntegrityViolationException e) {
            if (messages.existsByDialogIdAndOutboundAndRemoteId(dialog.id, false, remote)) return;
            throw e;
        }
        dialogs.touch(dialog.id, time);
        if (!dialog.autoReply || expired(source) || source.content.isBlank()) return;
        executor.execute(() -> {
            try {
                var current = require(owner, dialog.id);
                if (!current.autoReply || expired(source)) return;
                String input = source.content.strip();
                boolean menu = input.equals("/帮助") || input.equals("/help") || input.equals("/ai");
                String answer = menu ? HELP : input.equals("/时间") ? time() : generate(current, input);
                send(current, source, answer, menu, null, true);
            } catch (RuntimeException e) {
                log.warn("私聊自动回复未完成 dialog={} 类型={}", dialog.id, e.getClass().getSimpleName());
            }
        });
    }

    private OfficialDialog findOrCreate(Long owner, String app, String peer, long time) {
        var existing = dialogs.findByOwnerIdAndAppIdAndPeer(owner, app, peer);
        if (existing.isPresent()) return existing.get();
        try {
            return dialogs.saveAndFlush(new OfficialDialog(owner, app, peer, time));
        } catch (DataIntegrityViolationException e) {
            return dialogs.findByOwnerIdAndAppIdAndPeer(owner, app, peer).orElseThrow(() -> e);
        }
    }

    private OfficialDirectMessage latest(OfficialDialog dialog) {
        return messages.findFirstByDialogIdAndOutboundFalseOrderByCreatedMsDescIdDesc(dialog.id).orElse(null);
    }

    String draft(Long owner, long id) {
        var dialog = require(owner, id);
        var source = latest(dialog);
        if (source == null || source.content.isBlank()) throw new BizException(400, "最近的私信没有文字");
        return generate(dialog, source.content.strip());
    }

    private String generate(OfficialDialog dialog, String input) {
        if (!limiter.isAllowed("official:dm:ai:" + dialog.ownerId, 10, 1)) throw new BizException(429, "AI 请求过于频繁");
        String prompt = input.startsWith("/ai ") ? input.substring(4).strip() : input;
        String session = "qqai-c2c-" + dialog.id;
        var reply = chat.chat(new ChatRequest(dialog.ownerId, session, prompt, List.of(),
                null, null, null, session, null, ChatPurpose.CHAT));
        if (reply == null || reply.text() == null || reply.text().isBlank()) throw new BizException(502, "AI 未返回文字");
        return limit(reply.text(), 2000);
    }

    void manual(Long owner, long id, String text, boolean menu, MultipartFile file, boolean active) {
        var dialog = require(owner, id);
        var source = active ? null : latest(dialog);
        if (!active && source == null) throw new BizException(409, "没有可回复的消息");
        send(dialog, source, text, menu, file, false);
    }

    private boolean expired(OfficialDirectMessage source) {
        return source.createdMs + WINDOW_MS <= System.currentTimeMillis();
    }

    private void send(OfficialDialog dialog, OfficialDirectMessage source, String text, boolean menu,
                      MultipartFile file, boolean automatic) {
        if (source != null && expired(source)) throw new BizException(409, "被动回复已过期");
        if (!limiter.isAllowed("official:dm:send:" + dialog.appId, 30, 1)) throw new BizException(429, "发送过于频繁");
        Payload payload = file == null ? content.text(text, menu) : content.media(dialog, file, gateway);
        // AI 和上传都可能耗时，发出消息前重新验证所有者、自动回复授权和时间窗口。
        var current = require(dialog.ownerId, dialog.id);
        if (automatic && !current.autoReply) return;
        if (source != null) {
            if (expired(source)) throw new BizException(409, "被动回复已过期");
            int seq = sequencer.next("c2c:" + current.appId + ":" + current.peer, source.remoteId);
            payload.body().put("msg_id", source.remoteId).put("msg_seq", seq);
        }
        String receipt = gateway.postDirect(current, false, payload.body());
        long now = System.currentTimeMillis();
        try {
            messages.saveAndFlush(new OfficialDirectMessage(current.id, receipt, true, payload.text(), payload.attachments(), now));
            dialogs.touch(current.id, now);
        } catch (RuntimeException e) {
            throw new BizException(500, "QQ 已确认发送，本地记录保存失败，请勿重复发送");
        }
    }
}
