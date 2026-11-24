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

/** QQ 官方机器人的 ImGateway 实现。 */
@Service
public class OfficialImAdapter implements ImGateway {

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
            } else {
                return new ImSendResult(false, null, "官方通道暂不支持消息段: " + type);
            }
        }
        if (text.length() == 0) {
            return new ImSendResult(false, null, "官方通道消息内容为空");
        }
        if (replyMessageId == null || replyMessageId.isBlank()) {
            return sendGroupMessage(groupId, text.toString());
        }
        int seq = sequencer.next(groupId, replyMessageId);
        boolean ok = gateway.sendGroupMessage(groupId, text.toString(), replyMessageId, seq);
        return ok ? new ImSendResult(true, null, null)
                : new ImSendResult(false, null, "官方机器人发送失败（未连接、频控或消息已过期）");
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
        return new ImUploadResult(false, null, "官方通道文件上传尚未接入");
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
