package com.qqai.adapter.im;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.qqai.capability.im.ImGateway;
import com.qqai.capability.im.ImLoginInfo;
import com.qqai.capability.im.ImSendResult;
import com.qqai.capability.im.ImUploadResult;
import com.qqai.service.ImChannelService;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Service;

/**
 * 按当前 IM 渠道路由到 NapCat 或官方适配器。
 *
 * <p>官方模式的多数方法没有 QQ 登录/换号语义，调用方应先看渠道能力；
 * 这里保留同一契约是为了让现有控制器不用大改。</p>
 */
@Primary
@Service
public class RoutingImGateway implements ImGateway {

    private final NapCatImAdapter napCat;
    private final OfficialImAdapter official;
    private final ImChannelService channelService;

    public RoutingImGateway(NapCatImAdapter napCat, OfficialImAdapter official, ImChannelService channelService) {
        this.napCat = napCat;
        this.official = official;
        this.channelService = channelService;
    }

    private ImGateway delegate() {
        return channelService.currentProvider() == ImChannelService.Provider.OFFICIAL ? official : napCat;
    }

    @Override
    public boolean checkLoginStatus() throws Exception { return delegate().checkLoginStatus(); }

    @Override
    public ImLoginInfo loginInfo() throws Exception { return delegate().loginInfo(); }

    @Override
    public String getLoginQrCode() throws Exception { return delegate().getLoginQrCode(); }

    @Override
    public String getQrCodePath() throws Exception { return delegate().getQrCodePath(); }

    @Override
    public String getWebUiUrl() { return delegate().getWebUiUrl(); }

    @Override
    public boolean sendPrivateMessage(String qq, String message) { return delegate().sendPrivateMessage(qq, message); }

    @Override
    public ImSendResult sendGroupMessage(String groupId, String text) {
        return delegate().sendGroupMessage(groupId, text);
    }

    @Override
    public ImSendResult sendGroupSegments(String groupId, ArrayNode segments) {
        return delegate().sendGroupSegments(groupId, segments);
    }

    @Override
    public boolean sendGroupPoke(String groupId, String userId) {
        return delegate().sendGroupPoke(groupId, userId);
    }

    @Override
    public boolean setMessageReaction(String messageId, String emojiId, boolean set) {
        return delegate().setMessageReaction(messageId, emojiId, set);
    }

    @Override
    public ImSendResult sendGroupForward(String groupId, ArrayNode nodes) {
        return delegate().sendGroupForward(groupId, nodes);
    }

    @Override
    public ImUploadResult uploadPrivateFile(String qq, String filePath, String fileName) {
        return delegate().uploadPrivateFile(qq, filePath, fileName);
    }

    @Override
    public ImUploadResult uploadGroupFile(String groupId, String filePath, String fileName) {
        return delegate().uploadGroupFile(groupId, filePath, fileName);
    }

    @Override
    public ImUploadResult uploadGroupFileReply(String groupId, String filePath, String fileName, String replyMessageId) {
        return delegate().uploadGroupFileReply(groupId, filePath, fileName, replyMessageId);
    }

    @Override
    public ArrayNode getGroupMemberList(String groupId, boolean noCache) throws Exception {
        return delegate().getGroupMemberList(groupId, noCache);
    }

    @Override
    public String getStrangerNickname(String qqNumber) { return delegate().getStrangerNickname(qqNumber); }

    @Override
    public void checkAndAutoConfigureNewQq() throws Exception { delegate().checkAndAutoConfigureNewQq(); }
}
