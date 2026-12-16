package com.qqai.im.official;

import com.qqai.entity.Message;
import com.qqai.exception.BizException;
import com.qqai.service.GptSovitsService;
import com.qqai.service.MessageService;
import com.qqai.service.UserOfficialBotService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.test.util.ReflectionTestUtils;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** 批次 B：官方 TTS 的归属校验、路径安全与 msg_seq 分配。 */
class OfficialTtsServiceTest {

    @TempDir
    Path tempDir;

    private GptSovitsService gptSovits;
    private UserOfficialBotService userBots;
    private OfficialBotGateway gateway;
    private MessageService messageService;
    private OfficialTtsService service;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() throws Exception {
        gptSovits = mock(GptSovitsService.class);
        userBots = mock(UserOfficialBotService.class);
        gateway = mock(OfficialBotGateway.class);
        messageService = mock(MessageService.class);
        ObjectProvider<MessageService> provider = mock(ObjectProvider.class);
        when(provider.getObject()).thenReturn(messageService);
        when(userBots.active()).thenReturn(Optional.empty());
        when(gateway.uploadGroupMedia(anyString(), anyInt(), anyString(), any(byte[].class)))
                .thenReturn("file-info-1");
        when(gateway.sendGroupMedia(anyString(), anyString(), any(), anyInt())).thenReturn(true);
        when(gateway.groupName(anyString())).thenReturn("测试官方群");

        service = new OfficialTtsService(gptSovits, userBots, gateway, provider,
                new OfficialReplySequencer(), new OfficialBotIdentity());
        ReflectionTestUtils.setField(service, "uploadBaseDir", tempDir.toString());
        ReflectionTestUtils.setField(service, "localImagePath", tempDir.resolve("images").toString());
    }

    private String writeWav(String relative) throws Exception {
        Path file = tempDir.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.write(file, new byte[]{1, 2, 3, 4});
        return "/uploads/" + relative.replace('\\', '/');
    }

    @Test
    void rejectsReplyTargetFromAnotherGroup() throws Exception {
        when(gptSovits.generateVoice(anyString(), any(), any())).thenReturn(writeWav("tts/1/cache/a.wav"));
        Message other = new Message();
        other.setId(9L);
        other.setGroupId("OTHER_GROUP");
        other.setMessageId("src-1");
        when(messageService.getMessageById(9L)).thenReturn(Optional.of(other));

        BizException ex = assertThrows(BizException.class,
                () -> service.send("GROUP_A", "你好", null, 9L));
        assertEquals(400, ex.getCode());
        verify(gateway, never()).sendGroupMedia(anyString(), anyString(), any(), anyInt());
    }

    @Test
    void expiredPassiveWindowRejectsBeforeSynthesisCopyOrUpload() throws Exception {
        Message source = new Message();
        source.setId(5L);
        source.setGroupId("GROUP_A");
        source.setMessageId("src-5");
        when(messageService.getMessageById(5L)).thenReturn(Optional.of(source));
        when(gateway.passiveReplyBlockedReason("GROUP_A", "src-5"))
                .thenReturn("官方被动回复窗口已过（源消息接收超过 60 分钟），请等待群成员重新发言");

        BizException ex = assertThrows(BizException.class,
                () -> service.send("GROUP_A", "你好", null, 5L));

        assertEquals(503, ex.getCode());
        assertTrue(ex.getMessage().contains("被动回复窗口已过"));
        verify(gptSovits, never()).generateVoice(anyString(), any(), any());
        verify(gateway, never()).uploadGroupMedia(anyString(), anyInt(), anyString(), any(byte[].class));
        verify(gateway, never()).sendGroupMedia(anyString(), anyString(), any(), anyInt());
    }

    @Test
    void exhaustedActiveQuotaRejectsBeforeSynthesisOrUpload() throws Exception {
        when(gateway.activeMessageBlockedReason("GROUP_A"))
                .thenReturn("官方主动消息已达本群每分钟本地上限（20 条），请稍后重试或等待成员发言");

        BizException ex = assertThrows(BizException.class,
                () -> service.send("GROUP_A", "你好", null, null));

        assertEquals(503, ex.getCode());
        assertTrue(ex.getMessage().contains("每分钟本地上限"));
        verify(gptSovits, never()).generateVoice(anyString(), any(), any());
        verify(gateway, never()).uploadGroupMedia(anyString(), anyInt(), anyString(), any(byte[].class));
        verify(gateway, never()).sendGroupMedia(anyString(), anyString(), any(), anyInt());
    }

    @Test
    void rejectsPathOutsideUploadRoot() throws Exception {
        when(gptSovits.generateVoice(anyString(), any(), any())).thenReturn("/uploads/../secret.wav");
        assertFalse(service.send("GROUP_A", "你好", null, null));
        verify(gateway, never()).uploadGroupMedia(anyString(), anyInt(), anyString(), any(byte[].class));
    }

    @Test
    void missingFileReturnsFalse() throws Exception {
        when(gptSovits.generateVoice(anyString(), any(), any())).thenReturn("/uploads/tts/1/cache/missing.wav");
        assertFalse(service.send("GROUP_A", "你好", null, null));
    }

    @Test
    void sendsWithIncrementingSeqAndCopiesToGroupMedia() throws Exception {
        when(gptSovits.generateVoice(anyString(), any(), any())).thenReturn(writeWav("tts/1/cache/a.wav"));
        Message source = new Message();
        source.setId(5L);
        source.setGroupId("GROUP_A");
        source.setMessageId("src-5");
        when(messageService.getMessageById(5L)).thenReturn(Optional.of(source));

        assertTrue(service.send("GROUP_A", "第一条", null, 5L));
        assertTrue(service.send("GROUP_A", "第二条", null, 5L));

        verify(gateway).sendGroupMedia("GROUP_A", "file-info-1", "src-5", 1);
        verify(gateway).sendGroupMedia("GROUP_A", "file-info-1", "src-5", 2);
        verify(messageService, times(2)).saveMessage(any(Message.class));
        // 群媒体副本必须存在，否则其他群成员播放会 403
        Path groupDir = tempDir.resolve("images").resolve("voice").resolve("GROUP_A");
        assertTrue(Files.isDirectory(groupDir));
        try (var files = Files.list(groupDir)) {
            assertEquals(1, files.count());
        }
    }
}
