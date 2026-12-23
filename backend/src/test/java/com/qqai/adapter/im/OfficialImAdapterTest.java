package com.qqai.adapter.im;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.qqai.capability.im.ImSendResult;
import com.qqai.capability.im.ImUploadResult;
import com.qqai.im.official.OfficialBotGateway;
import com.qqai.im.official.OfficialReplySequencer;
import com.qqai.service.ImChannelService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** 官方 ImGateway：网页回复/文本段要转成官方被动消息，不能直接判为“不支持”。 */
class OfficialImAdapterTest {

    private OfficialBotGateway gateway;
    private OfficialReplySequencer sequencer;
    private OfficialImAdapter adapter;
    private final ObjectMapper mapper = new ObjectMapper();

    @BeforeEach
    void setUp() {
        gateway = mock(OfficialBotGateway.class);
        sequencer = mock(OfficialReplySequencer.class);
        adapter = new OfficialImAdapter(gateway, mock(ImChannelService.class), sequencer);
        when(gateway.sendGroupMessage(anyString(), anyString())).thenReturn(true);
        when(gateway.sendGroupMessage(anyString(), anyString(), anyString(), anyInt())).thenReturn(true);
        when(gateway.sendGroupTextWithReceipt(anyString(), anyString(), nullable(String.class), anyInt()))
                .thenReturn(new ImSendResult(true, "out-1", null));
        when(sequencer.next(anyString(), anyString())).thenReturn(2);
    }

    private ArrayNode segments() {
        return mapper.createArrayNode();
    }

    @Test
    void replySegmentBecomesPassiveMessage() {
        ArrayNode segments = segments();
        segments.addObject().put("type", "reply").putObject("data").put("id", "src-1");
        segments.addObject().put("type", "text").putObject("data").put("text", "网页回复");

        ImSendResult result = adapter.sendGroupSegments("G1", segments);

        assertTrue(result.success());
        assertEquals("out-1", result.messageId());
        verify(gateway).sendGroupTextWithReceipt("G1", "网页回复", "src-1", 2);
    }

    @Test
    void plainTextStillWorks() {
        ArrayNode segments = segments();
        segments.addObject().put("type", "text").putObject("data").put("text", "hello");

        ImSendResult result = adapter.sendGroupSegments("G1", segments);

        assertTrue(result.success());
        assertEquals("out-1", result.messageId());
        verify(gateway).sendGroupTextWithReceipt("G1", "hello", null, 1);
    }

    @Test
    void unsupportedSegmentIsReportedNotSwallowed() {
        ArrayNode segments = segments();
        segments.addObject().put("type", "video").putObject("data").put("file", "x.mp4");

        ImSendResult result = adapter.sendGroupSegments("G1", segments);

        assertFalse(result.success());
        assertTrue(result.errorMessage().contains("video"));
        verify(gateway, never()).sendGroupTextWithReceipt(anyString(), anyString(), any(), anyInt());
        verify(gateway, never()).sendGroupMessage(anyString(), anyString(), anyString(), anyInt());
    }

    @Test
    void base64ImageIsUploadedThenSentWithTextAsSeparateMessage() {
        byte[] bytes = new byte[]{(byte) 0x89, 0x50, 0x4e, 0x47, 1, 2, 3};
        ArrayNode segments = segments();
        segments.addObject().put("type", "image").putObject("data")
                .put("file", "base64://" + Base64.getEncoder().encodeToString(bytes)).put("name", "猫猫.png");
        segments.addObject().put("type", "text").putObject("data").put("text", "看这张");
        when(gateway.uploadGroupMedia("G1", 1, "猫猫.png", bytes)).thenReturn("file-info-img");
        when(gateway.sendGroupMedia(eq("G1"), eq("file-info-img"), isNull(), eq(1))).thenReturn(true);

        ImSendResult result = adapter.sendGroupSegments("G1", segments);

        assertTrue(result.success());
        verify(gateway).uploadGroupMedia("G1", 1, "猫猫.png", bytes);
        verify(gateway).sendGroupMedia("G1", "file-info-img", null, 1);
        verify(gateway).sendGroupMessage("G1", "看这张");
    }

    @Test
    void replyImageAndAtShareSourceButUseDistinctSequences() {
        byte[] bytes = new byte[]{1, 2, 3, 4};
        ArrayNode segments = segments();
        segments.addObject().put("type", "reply").putObject("data").put("id", "src-1");
        segments.addObject().put("type", "at").putObject("data").put("qq", "10001");
        segments.addObject().put("type", "image").putObject("data")
                .put("file", "base64://" + Base64.getEncoder().encodeToString(bytes)).put("name", "pic.jpg");
        segments.addObject().put("type", "text").putObject("data").put("text", "看这里");
        when(gateway.uploadGroupMedia("G1", 1, "pic.jpg", bytes)).thenReturn("fi-1");
        when(gateway.sendGroupMedia(eq("G1"), eq("fi-1"), eq("src-1"), anyInt())).thenReturn(true);
        when(gateway.sendGroupMessage(eq("G1"), eq("<@10001>看这里"), eq("src-1"), anyInt())).thenReturn(true);
        when(sequencer.next("G1", "src-1")).thenReturn(2, 3);

        ImSendResult result = adapter.sendGroupSegments("G1", segments);

        assertTrue(result.success());
        verify(gateway).sendGroupMedia("G1", "fi-1", "src-1", 2);
        verify(gateway).sendGroupMessage("G1", "<@10001>看这里", "src-1", 3);
    }

    @Test
    void oversizedImageIsRejectedBeforeUpload() {
        byte[] bytes = new byte[(int) OfficialImAdapter.MAX_OFFICIAL_UPLOAD_BYTES + 1];
        ArrayNode segments = segments();
        segments.addObject().put("type", "image").putObject("data")
                .put("file", "base64://" + Base64.getEncoder().encodeToString(bytes)).put("name", "big.png");

        ImSendResult result = adapter.sendGroupSegments("G1", segments);

        assertFalse(result.success());
        assertTrue(result.errorMessage().contains("5MB"));
        verify(gateway, never()).uploadGroupMedia(anyString(), anyInt(), anyString(), any());
    }

    @Test
    void uploadFailureDoesNotSendEmptyMedia() {
        byte[] bytes = new byte[]{9, 8, 7};
        ArrayNode segments = segments();
        segments.addObject().put("type", "image").putObject("data")
                .put("file", "base64://" + Base64.getEncoder().encodeToString(bytes)).put("name", "x.png");
        when(gateway.uploadGroupMedia(anyString(), anyInt(), anyString(), any())).thenReturn("");

        ImSendResult result = adapter.sendGroupSegments("G1", segments);

        assertFalse(result.success());
        verify(gateway, never()).sendGroupMedia(anyString(), anyString(), any(), anyInt());
    }

    @Test
    void fileReplyKeepsSourceIdAndSequence(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("test.txt");
        byte[] bytes = "reply".getBytes();
        Files.write(file, bytes);
        when(gateway.uploadGroupMedia("G1", 4, "test.txt", bytes)).thenReturn("file");
        when(gateway.sendGroupMedia("G1", "file", "source", 2)).thenReturn(true);
        assertTrue(adapter.uploadGroupFileReply("G1", file.toString(), "test.txt", "source").success());
        verify(gateway).passiveReplyBlockedReason("G1", "source");
        verify(gateway, never()).activeMessageBlockedReason(anyString());
    }

    @Test
    void localFileIsUploadedAsType4AndSentActively(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("报告.txt");
        byte[] bytes = "hello official".getBytes();
        Files.write(file, bytes);
        when(gateway.uploadGroupMedia("G1", 4, "报告.txt", bytes)).thenReturn("fi-file");
        when(gateway.sendGroupMedia(eq("G1"), eq("fi-file"), isNull(), eq(1))).thenReturn(true);

        ImUploadResult result = adapter.uploadGroupFile("G1", file.toString(), "C:\\fakepath\\报告.txt");

        assertTrue(result.success());
        verify(gateway).uploadGroupMedia("G1", 4, "报告.txt", bytes);
        verify(gateway).sendGroupMedia("G1", "fi-file", null, 1);
    }

    @Test
    void uploadFileRejectsMissingAndReportsLimit() {
        assertEquals(OfficialImAdapter.MAX_OFFICIAL_UPLOAD_BYTES, adapter.maxMediaUploadBytes());
        assertFalse(adapter.uploadGroupFile("G1", "Z:\\no-such-file.bin", "a.bin").success());
    }

    @Test
    void passiveWindowDenialIsReturnedBeforeAnyUploadOrSend() {
        ArrayNode segments = segments();
        segments.addObject().put("type", "reply").putObject("data").put("id", "old-msg");
        segments.addObject().put("type", "image").putObject("data")
                .put("file", "base64://AQID").put("name", "x.png");
        when(gateway.passiveReplyBlockedReason("G1", "old-msg"))
                .thenReturn("官方被动回复窗口已过（源消息接收超过 60 分钟），请等待群成员重新发言");

        ImSendResult result = adapter.sendGroupSegments("G1", segments);

        assertFalse(result.success());
        assertTrue(result.errorMessage().contains("窗口已过"));
        verify(gateway, never()).uploadGroupMedia(anyString(), anyInt(), anyString(), any());
        verify(gateway, never()).sendGroupMedia(anyString(), anyString(), any(), anyInt());
        verify(gateway, never()).sendGroupMessage(anyString(), anyString(), anyString(), anyInt());
        verify(sequencer, never()).next(anyString(), anyString());
    }

    @Test
    void activeQuotaDenialForFileDoesNotUpload() {
        when(gateway.activeMessageBlockedReason("G1"))
                .thenReturn("官方主动消息已达本群每分钟本地上限（20 条），请稍后重试或等待成员发言");

        ImUploadResult result = adapter.uploadGroupFile("G1", "/does/not/need/to/exist.bin", "a.bin");

        assertFalse(result.success());
        assertTrue(result.errorMessage().contains("每分钟本地上限"));
        verify(gateway, never()).uploadGroupMedia(anyString(), anyInt(), anyString(), any());
    }
}
