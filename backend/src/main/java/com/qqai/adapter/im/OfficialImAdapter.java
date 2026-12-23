package com.qqai.adapter.im;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.qqai.capability.im.ImGateway;
import com.qqai.capability.im.ImLoginInfo;
import com.qqai.capability.im.ImSendResult;
import com.qqai.capability.im.ImUploadResult;
import com.qqai.im.official.OfficialBotGateway;
import com.qqai.service.ImChannelService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Service;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Base64;

/** QQ 官方机器人的 ImGateway 实现。 */
@Service
public class OfficialImAdapter implements ImGateway {

    /** 官方 files 接口用 Base64 直传的单文件上限（与 OfficialBotGateway 保持一致）。 */
    public static final long MAX_OFFICIAL_UPLOAD_BYTES = 5L * 1024 * 1024;

    private final OfficialBotGateway gateway;
    private final ImChannelService channelService;
    private final com.qqai.im.official.OfficialReplySequencer sequencer;
    private final ObjectMapper mapper = new ObjectMapper();

    public OfficialImAdapter(OfficialBotGateway gateway, ImChannelService channelService,
                             com.qqai.im.official.OfficialReplySequencer sequencer) {
        this.gateway = gateway;
        this.channelService = channelService;
        this.sequencer = sequencer;
    }

    @Override
    public boolean checkLoginStatus() {
        return gateway.isOnline();
    }

    @Override
    public ImLoginInfo loginInfo() {
        if (!gateway.isOnline()) return null;
        return new ImLoginInfo(0L, channelService.officialBotName());
    }

    @Override
    public String getLoginQrCode() {
        String url = channelService.officialAddQrUrl();
        return url == null || url.isBlank() ? "" : url;
    }

    @Override
    public String getQrCodePath() {
        return "";
    }

    @Override
    public String getWebUiUrl() {
        return "https://q.qq.com/";
    }

    @Override
    public boolean sendPrivateMessage(String qq, String message) {
        return false;
    }

    @Override
    public ImSendResult sendGroupMessage(String groupId, String text) {
        return gateway.sendGroupMessage(groupId, text)
                ? new ImSendResult(true, null, null)
                : new ImSendResult(false, null, "官方机器人发送失败（未连接、频控或非群成员）");
    }

    @Override
    public ImSendResult sendGroupSegments(String groupId, ArrayNode segments) {
        if (segments == null || segments.isEmpty()) {
            return new ImSendResult(false, null, "消息为空");
        }
        StringBuilder text = new StringBuilder();
        String replyMessageId = null;
        String imageRef = null;
        String imageName = null;
        for (JsonNode segment : segments) {
            String type = segment.path("type").asText("");
            if ("text".equals(type)) {
                text.append(segment.path("data").path("text").asText(""));
            } else if ("at".equals(type)) {
                String qq = segment.path("data").path("qq").asText("");
                if (!qq.isBlank()) text.append("<@").append(qq).append(">");
            } else if ("reply".equals(type)) {
                // 网页「回复」走官方被动消息：msg_id 来自被回复消息，msg_seq 每次递增
                replyMessageId = segment.path("data").path("id").asText("");
            } else if ("image".equals(type)) {
                if (imageRef != null) {
                    return new ImSendResult(false, null, "官方通道单条消息仅支持一张图片");
                }
                imageRef = segment.path("data").path("file").asText("");
                imageName = segment.path("data").path("name").asText("");
            } else {
                return new ImSendResult(false, null, "官方通道暂不支持消息段: " + type);
            }
        }
        if (imageRef != null) {
            String denied = admissionDeniedReason(groupId, replyMessageId);
            if (denied != null) return new ImSendResult(false, null, denied);
            return sendImage(groupId, imageRef, imageName, text.toString(), replyMessageId);
        }
        if (text.length() == 0) {
            return new ImSendResult(false, null, "官方通道消息内容为空");
        }
        String denied = admissionDeniedReason(groupId, replyMessageId);
        if (denied != null) return new ImSendResult(false, null, denied);
        int seq = replyMessageId == null || replyMessageId.isBlank() ? 1 : sequencer.next(groupId, replyMessageId);
        return gateway.sendGroupTextWithReceipt(groupId, text.toString(), replyMessageId, seq);
    }

    /** 提前给出窗口/主动频控的本地面向用户原因；真正发送时网关仍会原子复核。 */
    private String admissionDeniedReason(String groupId, String replyMessageId) {
        if (replyMessageId != null && !replyMessageId.isBlank()) {
            return gateway.passiveReplyBlockedReason(groupId, replyMessageId);
        }
        return gateway.activeMessageBlockedReason(groupId);
    }

    /**
     * 官方富媒体没有图文混排：先上传图片并以 msg_type=7 发送，再单独发送附带文字/@。
     * 文字为空时只发图片；两者共享同一个被回复 msg_id，但各自取不同的 msg_seq。
     */
    private ImSendResult sendImage(String groupId, String imageRef, String imageName,
                                    String text, String replyMessageId) {
        byte[] data = readImageBytes(imageRef);
        if (data == null || data.length == 0) {
            return new ImSendResult(false, null, "官方通道无法读取待发送图片");
        }
        if (data.length > MAX_OFFICIAL_UPLOAD_BYTES) {
            return new ImSendResult(false, null, "官方通道单文件最大支持 5MB");
        }
        String fileName = resolveFileName(imageName, imageRef, "image.png");
        String fileInfo = gateway.uploadGroupMedia(groupId, 1, fileName, data);
        if (fileInfo == null || fileInfo.isBlank()) {
            return new ImSendResult(false, null, "官方通道图片上传失败（可能超过 5MB、格式不支持或机器人未连接）");
        }
        boolean passive = replyMessageId != null && !replyMessageId.isBlank();
        int mediaSeq = passive ? sequencer.next(groupId, replyMessageId) : 1;
        boolean mediaOk = gateway.sendGroupMedia(groupId, fileInfo, passive ? replyMessageId : null, mediaSeq);
        if (!mediaOk) {
            return new ImSendResult(false, null, "官方机器人发送图片失败（未连接、频控或消息已过期）");
        }
        if (text.isEmpty()) {
            return new ImSendResult(true, null, null);
        }
        boolean textOk;
        if (passive) {
            textOk = gateway.sendGroupMessage(groupId, text, replyMessageId, sequencer.next(groupId, replyMessageId));
        } else {
            textOk = gateway.sendGroupMessage(groupId, text);
        }
        if (!textOk) {
            return new ImSendResult(false, null, "官方通道图片已发送，但附带文字发送失败（未连接、频控或消息已过期）");
        }
        return new ImSendResult(true, null, null);
    }

    private byte[] readImageBytes(String ref) {
        if (ref == null || ref.isBlank()) return null;
        try {
            if (ref.startsWith("base64://")) {
                return Base64.getDecoder().decode(ref.substring("base64://".length()));
            }
            Path path = Paths.get(ref);
            return Files.isRegularFile(path) ? Files.readAllBytes(path) : null;
        } catch (Exception e) {
            return null;
        }
    }

    private String resolveFileName(String preferred, String ref, String fallback) {
        String name = preferred == null ? "" : preferred.trim();
        if (name.isEmpty() && ref != null && !ref.startsWith("base64://")) {
            try {
                Path fileName = Paths.get(ref).getFileName();
                if (fileName != null) name = fileName.toString();
            } catch (Exception ignored) {
                // 回退到默认名
            }
        }
        name = name.replace('\\', '/');
        int slash = name.lastIndexOf('/');
        if (slash >= 0) name = name.substring(slash + 1);
        return name.isBlank() ? fallback : name;
    }

    private static String cleanFileName(String preferred, Path path) {
        String name = preferred == null ? "" : preferred.replace('\\', '/').trim();
        int slash = name.lastIndexOf('/');
        if (slash >= 0) name = name.substring(slash + 1);
        if (name.isBlank() && path.getFileName() != null) name = path.getFileName().toString();
        return name.isBlank() ? "file.bin" : name;
    }

    @Override
    public boolean sendGroupPoke(String groupId, String userId) {
        return false;  // 官方 OpenAPI 无戳一戳
    }

    @Override
    public boolean setMessageReaction(String messageId, String emojiId, boolean set) {
        return false;  // 官方 OpenAPI 无表情回应接口
    }

    @Override
    public ImSendResult sendGroupForward(String groupId, com.fasterxml.jackson.databind.node.ArrayNode nodes) {
        return new ImSendResult(false, null, "官方通道不支持合并转发");
    }

    @Override
    public ImUploadResult uploadPrivateFile(String qq, String filePath, String fileName) {
        return new ImUploadResult(false, null, "官方通道不支持私聊发文件");
    }

    @Override
    public ImUploadResult uploadGroupFile(String groupId, String filePath, String fileName) {
        return uploadGroupFileReply(groupId, filePath, fileName, null);
    }

    @Override
    public ImUploadResult uploadGroupFileReply(String groupId, String filePath, String fileName, String replyMessageId) {
        if (filePath == null || filePath.isBlank()) {
            return new ImUploadResult(false, null, "官方通道待发送文件路径为空");
        }
        String denied = admissionDeniedReason(groupId, replyMessageId);
        if (denied != null) {
            return new ImUploadResult(false, null, denied);
        }
        try {
            Path path = Paths.get(filePath);
            if (!Files.isRegularFile(path)) {
                return new ImUploadResult(false, null, "官方通道待发送文件不存在");
            }
            if (Files.size(path) > MAX_OFFICIAL_UPLOAD_BYTES) {
                return new ImUploadResult(false, null, "官方通道单文件最大支持 5MB");
            }
            byte[] bytes = Files.readAllBytes(path);
            if (bytes.length == 0) {
                return new ImUploadResult(false, null, "官方通道待发送文件为空");
            }
            String name = cleanFileName(fileName, path);
            String fileInfo = gateway.uploadGroupMedia(groupId, 4, name, bytes);
            if (fileInfo == null || fileInfo.isBlank()) {
                return new ImUploadResult(false, null, "官方通道文件上传失败（可能超过 5MB 或机器人未连接）");
            }
            int seq = replyMessageId == null || replyMessageId.isBlank() ? 1 : sequencer.next(groupId, replyMessageId);
            boolean sent = gateway.sendGroupMedia(groupId, fileInfo, replyMessageId, seq);
            return sent
                    ? new ImUploadResult(true, null, null)
                    : new ImUploadResult(false, null, "官方机器人发送文件失败（未连接或主动频控）");
        } catch (com.qqai.exception.BizException e) {
            throw e;
        } catch (Exception e) {
            return new ImUploadResult(false, null, "官方通道读取待发送文件失败");
        }
    }

    @Override
    public long maxMediaUploadBytes() {
        return MAX_OFFICIAL_UPLOAD_BYTES;
    }

    @Override
    public ArrayNode getGroupMemberList(String groupId, boolean noCache) {
        JsonNode resp = gateway.listMembers(groupId, 30);
        ArrayNode out = mapper.createArrayNode();
        if (resp == null) return out;
        JsonNode data = resp.path("data");
        if (!data.isArray()) return out;
        for (JsonNode item : data) {
            ObjectNode row = out.addObject();
            row.put("user_id", item.path("member_openid").asText(item.path("id").asText("")));
            row.put("nickname", item.path("username").asText(""));
            row.put("card", "");
            row.put("role", item.path("member_role").asText("member"));
        }
        return out;
    }

    @Override
    public String getStrangerNickname(String qqNumber) {
        return null;
    }

    @Override
    public void checkAndAutoConfigureNewQq() {
        // 官方机器人没有 QQ 登录/换号流程
    }
}
