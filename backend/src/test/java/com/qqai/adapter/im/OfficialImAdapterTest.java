package com.qqai.adapter.im;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.qqai.capability.im.ImSendResult;
import com.qqai.im.official.OfficialBotGateway;
import com.qqai.im.official.OfficialReplySequencer;
import com.qqai.service.ImChannelService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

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
        verify(gateway).sendGroupMessage("G1", "网页回复", "src-1", 2);
    }

    @Test
    void plainTextStillWorks() {
        ArrayNode segments = segments();
        segments.addObject().put("type", "text").putObject("data").put("text", "hello");

        ImSendResult result = adapter.sendGroupSegments("G1", segments);

        assertTrue(result.success());
        verify(gateway).sendGroupMessage("G1", "hello");
    }

    @Test
    void unsupportedSegmentIsReportedNotSwallowed() {
        ArrayNode segments = segments();
        segments.addObject().put("type", "image").putObject("data").put("file", "x.png");

        ImSendResult result = adapter.sendGroupSegments("G1", segments);

        assertFalse(result.success());
        assertTrue(result.errorMessage().contains("image"));
        verify(gateway, never()).sendGroupMessage(anyString(), anyString(), anyString(), anyInt());
    }
}
