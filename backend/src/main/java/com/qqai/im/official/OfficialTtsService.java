package com.qqai.im.official;

import com.qqai.entity.Message;
import com.qqai.service.GptSovitsService;
import com.qqai.service.MessageService;
import com.qqai.service.UserOfficialBotService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

/** 官方群 TTS：GPT-SoVITS -> 官方 files 上传 -> msg_type=7 发送。 */
@Service
public class OfficialTtsService {

    private static final Logger log = LoggerFactory.getLogger(OfficialTtsService.class);

    private final GptSovitsService gptSovitsService;
    private final UserOfficialBotService userBots;
    private final OfficialBotGateway gateway;
    private final ObjectProvider<MessageService> messageServiceProvider;

    @Value("${file.upload.base-dir:uploads}")
    private String uploadBaseDir;

    public OfficialTtsService(GptSovitsService gptSovitsService, UserOfficialBotService userBots,
                              OfficialBotGateway gateway, ObjectProvider<MessageService> messageServiceProvider) {
        this.gptSovitsService = gptSovitsService;
        this.userBots = userBots;
        this.gateway = gateway;
        this.messageServiceProvider = messageServiceProvider;
    }

    public boolean send(String groupOpenid, String text, String character, Long replyToDbId) throws Exception {
        Long owner = userBots.active().map(b -> b.getUserId()).orElse(null);
        String voiceUrl = gptSovitsService.generateVoice(text, owner, character);
        if (voiceUrl == null || !voiceUrl.startsWith("/uploads/")) {
            log.warn("官方 TTS 未生成可上传文件 url={}", voiceUrl);
            return false;
        }
        Path file = Paths.get(uploadBaseDir, voiceUrl.substring("/uploads/".length())).normalize();
        if (!Files.isRegularFile(file)) {
            log.warn("官方 TTS 文件不存在 path={}", file);
            return false;
        }
        byte[] bytes = Files.readAllBytes(file);
        String fileInfo = gateway.uploadGroupMedia(groupOpenid, 3, file.getFileName().toString(), bytes);
        if (fileInfo == null || fileInfo.isBlank()) return false;
        String sourceMessageId = null;
        if (replyToDbId != null) {
            Message source = messageServiceProvider.getObject().getMessageById(replyToDbId).orElse(null);
            if (source != null) sourceMessageId = source.getMessageId();
        }
        boolean sent = gateway.sendGroupMedia(groupOpenid, fileInfo, sourceMessageId, 1);
        if (sent) saveVoiceMessage(groupOpenid, voiceUrl);
        log.info("官方 TTS 发送 group={} sent={} bytes={}", shortId(groupOpenid), sent, bytes.length);
        return sent;
    }

    private void saveVoiceMessage(String groupOpenid, String voiceUrl) {
        try {
            Message msg = new Message();
            msg.setMessageId("official-tts-" + java.util.UUID.randomUUID());
            msg.setGroupId(groupOpenid);
            msg.setGroupName(gateway.groupName(groupOpenid));
            msg.setUserQq("official-bot");
            msg.setUserNickname("爱莉希雅");
            msg.setMessageType(Message.MessageType.VOICE);
            msg.setContent(voiceUrl);
            msg.setSelfMessage(true);
            msg.setSelfQq("official");
            msg.setSendTime(java.time.LocalDateTime.now());
            msg.setServerRecvMs(System.currentTimeMillis());
            messageServiceProvider.getObject().saveMessage(msg);
        } catch (Exception e) {
            log.warn("官方 TTS 消息入库失败: {}", e.getMessage());
        }
    }

    private static String shortId(String id) {
        if (id == null) return "";
        return id.length() <= 8 ? id : id.substring(0, 8);
    }
}
