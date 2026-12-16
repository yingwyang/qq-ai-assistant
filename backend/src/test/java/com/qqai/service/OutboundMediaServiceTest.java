package com.qqai.service;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.qqai.capability.im.ImGateway;
import com.qqai.capability.im.ImSendResult;
import com.qqai.exception.BizException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.util.ReflectionTestUtils;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

/** 网页出站媒体：渠道上限提前拦截、适配器错误透传与图片段文件名携带。 */
class OutboundMediaServiceTest {

    private ImGateway imGateway;
    private MessageService messageService;
    private OutboundMediaService service;

    @BeforeEach
    void setUp(@TempDir Path dir) {
        imGateway = mock(ImGateway.class);
        messageService = mock(MessageService.class);
        service = new OutboundMediaService();
        ReflectionTestUtils.setField(service, "imGateway", imGateway);
        ReflectionTestUtils.setField(service, "messageService", messageService);
        ReflectionTestUtils.setField(service, "uploadBaseDir", dir.toString());
    }

    @Test
    void officialFiveMegabyteLimitIsRejectedBeforeWritingOrSending() {
        when(imGateway.maxMediaUploadBytes()).thenReturn(5L * 1024 * 1024);
        MockMultipartFile file = new MockMultipartFile("file", "big.png", "image/png", new byte[16]);
        // MultipartFile#getSize 是实际字节数；用 spy 模拟 5MB+1 而不分配大数组
        var spyFile = spy(file);
        doReturn(5L * 1024 * 1024 + 1).when(spyFile).getSize();

        BizException error = assertThrows(BizException.class,
                () -> service.sendMedia("G1", spyFile, "", null, java.util.List.of()));

        assertEquals(400, error.getCode());
        assertTrue(error.getMessage().contains("最大支持 5MB"));
        verify(imGateway, never()).sendGroupSegments(anyString(), any());
        verify(imGateway, never()).uploadGroupFile(anyString(), anyString(), anyString());
    }

    @Test
    void officialVeryLargeFileReportsChannelLimitInsteadOfGenericTwentyMegabyteMessage() {
        when(imGateway.maxMediaUploadBytes()).thenReturn(5L * 1024 * 1024);
        MockMultipartFile file = new MockMultipartFile("file", "huge.png", "image/png", new byte[16]);
        var spyFile = spy(file);
        doReturn(20L * 1024 * 1024 + 1).when(spyFile).getSize();

        BizException error = assertThrows(BizException.class,
                () -> service.sendMedia("G1", spyFile, "", null, java.util.List.of()));

        assertEquals(400, error.getCode());
        assertTrue(error.getMessage().contains("最大支持 5MB"));
        verify(imGateway, never()).sendGroupSegments(anyString(), any());
        verify(imGateway, never()).uploadGroupFile(anyString(), anyString(), anyString());
    }

    @Test
    void adapterFailureReasonIsPreservedForOfficialImage() {
        when(imGateway.maxMediaUploadBytes()).thenReturn(5L * 1024 * 1024);
        when(imGateway.sendGroupSegments(anyString(), any(ArrayNode.class)))
                .thenReturn(new ImSendResult(false, null, "官方被动回复窗口已过（源消息接收超过 60 分钟），请等待群成员重新发言"));
        MockMultipartFile file = new MockMultipartFile("file", "photo.png", "image/png",
                "png-data".getBytes(StandardCharsets.UTF_8));

        BizException error = assertThrows(BizException.class,
                () -> service.sendMedia("G1", file, "", null, java.util.List.of()));

        assertEquals(503, error.getCode());
        assertTrue(error.getMessage().contains("被动回复窗口已过"));
        verify(imGateway).sendGroupSegments(eq("G1"), argThat((ArrayNode segments) ->
                segments.findValuesAsText("name").contains("photo.png")));
    }
}
