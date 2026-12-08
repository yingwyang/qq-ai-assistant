package com.qqai.controller;

import com.qqai.common.SecurityHelper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * /api/messages/download 的 /uploads/** 分支必须按 MediaAccessFilter 的口径鉴权：
 * TTS 缓存只有生成者本人可取，archive/outbound 等中间产物只有管理员可取。
 */
class MessageControllerDownloadAclTest {

    private MessageController controller;
    private SecurityHelper securityHelper;

    @BeforeEach
    void setUp() throws Exception {
        controller = new MessageController();
        securityHelper = mock(SecurityHelper.class);
        when(securityHelper.getCurrentUserId()).thenReturn(25L);
        inject("securityHelper", securityHelper);
    }

    @Test
    void otherUsersTtsAudioIsForbidden() {
        var resp = controller.downloadFile("/uploads/tts/3/cache/abc.wav");

        assertEquals(403, resp.getStatusCode().value());
    }

    @Test
    void ownTtsAudioPassesAclAndFailsOnMissingFile() {
        var resp = controller.downloadFile("/uploads/tts/25/cache/abc.wav");

        assertEquals(404, resp.getStatusCode().value(), "ACL 通过后按文件是否存在返回 404");
    }

    @Test
    void serverArtifactsAreAdminOnly() {
        assertEquals(403, controller.downloadFile("/uploads/archive/x.jsonl").getStatusCode().value());
        assertEquals(403, controller.downloadFile("/uploads/outbound/x.png").getStatusCode().value());
        assertEquals(403, controller.downloadFile("/uploads/chat-tmp/x.bin").getStatusCode().value());
    }

    @Test
    void adminCanReachServerArtifacts() {
        when(securityHelper.isAdmin()).thenReturn(true);

        var resp = controller.downloadFile("/uploads/archive/x.jsonl");

        assertEquals(404, resp.getStatusCode().value(), "管理员放行后按文件是否存在返回 404");
    }

    @Test
    void avatarsStayBlockedThroughDownloadEndpoint() {
        when(securityHelper.isAdmin()).thenReturn(true);

        assertEquals(403, controller.downloadFile("/uploads/avatars/groups/g.jpg").getStatusCode().value());
    }

    private void inject(String name, Object value) throws Exception {
        Field f = MessageController.class.getDeclaredField(name);
        f.setAccessible(true);
        f.set(controller, value);
    }
}
