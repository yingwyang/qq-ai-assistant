package com.qqai.im.official;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.qqai.entity.Message;
import com.qqai.service.GroupService;
import com.qqai.service.ImChannelService;
import com.qqai.service.MessageService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

class OfficialMessageIngestServiceTest {

    private MessageService messageService;
    private GroupService groupService;
    private ImChannelService channelService;
    private OfficialMessageIngestService service;
    private final com.qqai.service.MediaDownloadService downloads = mock(com.qqai.service.MediaDownloadService.class);

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        messageService = mock(MessageService.class);
        groupService = mock(GroupService.class);
        channelService = mock(ImChannelService.class);
        ObjectProvider<MessageService> messageProvider = mock(ObjectProvider.class);
        ObjectProvider<GroupService> groupProvider = mock(ObjectProvider.class);
        when(messageProvider.getObject()).thenReturn(messageService);
        when(groupProvider.getObject()).thenReturn(groupService);
        when(channelService.officialAppId()).thenReturn("102appid");
        when(messageService.existsByMessageIdAndGroupId(anyString(), anyString())).thenReturn(false);
        when(messageService.saveMessage(any(Message.class))).thenAnswer(inv -> inv.getArgument(0));
        service = new OfficialMessageIngestService(messageProvider, groupProvider, channelService,
                org.mockito.Mockito.mock(OfficialReplyService.class),
                downloads,
                org.mockito.Mockito.mock(com.qqai.service.OfficialBindingService.class),
                new OfficialBotIdentity());
    }

    @Test
    void firstAndOnlyBroadcastHasLocalImage() throws Exception {
        when(downloads.downloadDirectUrlToLocal(anyString(), eq("G1"), eq("image"), anyString()))
                .thenReturn("/images/image/G1/photo.jpg");
        var event = new ObjectMapper().readTree("""
                {"id":"src","group_openid":"G1","author":{"member_openid":"peer"},"content":"配图",
                 "attachments":[{"content_type":"image/jpeg","url":"https://example.org/photo"}]}
                """);
        service.ingest(event);
        var saved = ArgumentCaptor.forClass(Message.class);
        verify(messageService).saveMessage(saved.capture());
        assertEquals("配图\n/images/image/G1/photo.jpg", saved.getValue().getContent());
    }

    @Test
    @DisplayName("官方群事件映射为 messages：groupId=group_openid，userQq=member_openid")
    void ingestMapsOpenidMessage() throws Exception {
        String body = "{\n" +
                "  \"id\":\"ROBOT1.0_test\",\n" +
                "  \"content\":\"大家早上好\",\n" +
                "  \"group_openid\":\"GROUP_OPENID_123\",\n" +
                "  \"author\":{\"member_openid\":\"MEMBER_OPENID_456\",\"username\":\"小明\",\"member_role\":\"member\",\"bot\":false},\n" +
                "  \"timestamp\":\"2026-11-14T10:00:00+08:00\"\n" +
                "}";
        JsonNode d = new ObjectMapper().readTree(body);

        service.ingest(d);

        ArgumentCaptor<Message> captor = ArgumentCaptor.forClass(Message.class);
        verify(messageService).saveMessage(captor.capture());
        Message saved = captor.getValue();
        assertEquals("ROBOT1.0_test", saved.getMessageId());
        assertEquals("GROUP_OPENID_123", saved.getGroupId());
        assertEquals("MEMBER_OPENID_456", saved.getUserQq());
        assertEquals("小明", saved.getUserNickname());
        assertEquals("大家早上好", saved.getContent());
        assertEquals(Message.MessageType.TEXT, saved.getMessageType());
        assertFalse(saved.isSelfMessage());
        verify(groupService).saveOfficialGroupInfo(eq("102appid"), eq("GROUP_OPENID_123"), anyString());
    }

    @Test
    @DisplayName("重复 msg_id 不重复入库")
    void duplicateIsSkipped() throws Exception {
        when(messageService.existsByMessageIdAndGroupId("dup", "g1")).thenReturn(true);
        JsonNode d = new ObjectMapper().readTree("{\"id\":\"dup\",\"group_openid\":\"g1\",\"author\":{\"member_openid\":\"m1\"},\"content\":\"x\"}");
        service.ingest(d);
        verify(messageService, never()).saveMessage(any(Message.class));
    }
}
