package com.qqai.im.official;

import com.qqai.entity.Message;
import com.qqai.exception.BizException;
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
import java.time.LocalDate;
import java.util.UUID;

/** 官方群 TTS：GPT-SoVITS -> 官方 files 上传 -> msg_type=7 发送。 */
@Service
public class OfficialTtsService {

    private static final Logger log = LoggerFactory.getLogger(OfficialTtsService.class);

    private final GptSovitsService gptSovitsService;
    private final UserOfficialBotService userBots;
    private final OfficialBotGateway gateway;
    private final ObjectProvider<MessageService> messageServiceProvider;
    private final OfficialReplySequencer sequencer;
    private final OfficialBotIdentity identity;

    @Value("${file.upload.base-dir:uploads}")
    private String uploadBaseDir;

    /** 群媒体根目录，与 MediaDownloadService 的 file.storage.local-path 保持一致。 */
    @Value("${file.storage.local-path:./uploads/images}")
    private String localImagePath;

    public OfficialTtsService(GptSovitsService gptSovitsService, UserOfficialBotService userBots,
                              OfficialBotGateway gateway, ObjectProvider<MessageService> messageServiceProvider,
                              OfficialReplySequencer sequencer, OfficialBotIdentity identity) {
        this.gptSovitsService = gptSovitsService;
        this.userBots = userBots;
        this.gateway = gateway;
        this.messageServiceProvider = messageServiceProvider;
        this.sequencer = sequencer;
        this.identity = identity;
    }

    /**
     * 合成并发送官方群语音。
     *
     * @param replyToDbId 被回复消息的数据库自增 id（可空）；非空时必须属于 groupOpenid
     * @return 是否发送成功
     */
    public boolean send(String groupOpenid, String text, String character, Long replyToDbId) throws Exception {
        // 先校验归属与本地窗口/主动配额，再合成语音、复制群媒体与上传；
        // 避免明知会被网关拒绝仍消耗 TTS 算力与上传请求。真正发送时网关仍会原子复核。
        String sourceMessageId = null;
        if (replyToDbId != null) {
            Message source = messageServiceProvider.getObject().getMessageById(replyToDbId).orElse(null);
            if (source == null) {
                throw new BizException(400, "被回复的消息不存在");
            }
            if (!groupOpenid.equals(source.getGroupId())) {
                // 跨群引用会把 msg_id 指到别的群，官方会返回 40034024，且属于越权引用
                throw new BizException(400, "被回复的消息不属于该群");
            }
            sourceMessageId = source.getMessageId();
            String blocked = gateway.passiveReplyBlockedReason(groupOpenid, sourceMessageId);
            if (blocked != null) {
                throw new BizException(503, blocked);
            }
        } else {
            String blocked = gateway.activeMessageBlockedReason(groupOpenid);
            if (blocked != null) {
                throw new BizException(503, blocked);
            }
        }

        Long owner = userBots.active().map(b -> b.getUserId()).orElse(null);
        String voiceUrl = gptSovitsService.generateVoice(text, owner, character);
        Path wav = resolveUploadFile(voiceUrl);
        if (wav == null) {
            log.warn("官方 TTS 未生成可上传文件 url={}", voiceUrl);
            return false;
        }
        byte[] bytes = Files.readAllBytes(wav);

        // 语音必须落到群媒体目录，否则 MediaAccessFilter 只允许 TTS 归属者本人播放，
        // 官方群里其他已绑定成员打开网页会 403
        String groupMediaUrl = copyToGroupMedia(wav, groupOpenid);
        String fileInfo = gateway.uploadGroupMedia(groupOpenid, 3, wav.getFileName().toString(), bytes);
        if (fileInfo == null || fileInfo.isBlank()) return false;

        int seq = sequencer.next(groupOpenid, sourceMessageId);
        boolean sent = gateway.sendGroupMedia(groupOpenid, fileInfo, sourceMessageId, seq);
        if (sent) {
            saveVoiceMessage(groupOpenid, groupMediaUrl != null ? groupMediaUrl : voiceUrl);
        }
        log.info("官方 TTS 发送 group={} sent={} bytes={} seq={}", shortId(groupOpenid), sent, bytes.length, seq);
        return sent;
    }

    /** 校验并解析 /uploads/... 到本地文件，拒绝越出上传根目录的路径。 */
    private Path resolveUploadFile(String voiceUrl) {
        if (voiceUrl == null || !voiceUrl.startsWith("/uploads/")) return null;
        Path base = Paths.get(uploadBaseDir).toAbsolutePath().normalize();
        Path file = base.resolve(voiceUrl.substring("/uploads/".length())).normalize();
        if (!file.startsWith(base)) {
            log.warn("官方 TTS 拒绝越界路径 url={} resolved={}", voiceUrl, file);
            return null;
        }
        return Files.isRegularFile(file) ? file : null;
    }

    /** 复制到 /images/voice/<group_openid>/<date>/，走群 ACL 供群成员播放。 */
    private String copyToGroupMedia(Path wav, String groupOpenid) {
        try {
            String date = LocalDate.now().toString();
            Path dir = Paths.get(localImagePath, "voice", groupOpenid, date);
            Files.createDirectories(dir);
            String fileName = UUID.randomUUID() + ".wav";
            Path target = dir.resolve(fileName);
            Files.copy(wav, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            return "/images/voice/" + groupOpenid + "/" + date + "/" + fileName;
        } catch (Exception e) {
            log.warn("官方 TTS 群媒体副本创建失败 group={}: {}", shortId(groupOpenid), e.getMessage());
            return null;
        }
    }

    private void saveVoiceMessage(String groupOpenid, String voiceUrl) {
        try {
            Message msg = new Message();
            msg.setMessageId("official-tts-" + UUID.randomUUID());
            msg.setGroupId(groupOpenid);
            msg.setGroupName(gateway.groupName(groupOpenid));
            msg.setUserQq("official-bot");
            msg.setUserNickname(identity.displayName("官方机器人"));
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
