package com.qqai.im.official;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.qqai.capability.chat.ChatProvider;
import com.qqai.capability.chat.ChatReply;
import com.qqai.common.RateLimiterService;
import com.qqai.common.SecurityHelper;
import com.qqai.entity.UserOfficialBot;
import com.qqai.exception.BizException;
import com.qqai.service.UserOfficialBotService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.time.Instant;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@DataJpaTest(showSql = false, properties = "app.secret-key=official-direct-test-only")
@org.springframework.context.annotation.Import(com.qqai.security.SecretCipher.class)
class OfficialDirectServiceTest {
    @Autowired OfficialDialogRepository dialogs;
    @Autowired OfficialDirectMessageRepository messages;
    final ObjectMapper json = new ObjectMapper();
    final OfficialBotGateway gateway = mock(OfficialBotGateway.class);
    final UserOfficialBotService bots = mock(UserOfficialBotService.class);
    final ChatProvider chat = mock(ChatProvider.class);
    final UserOfficialBot bot = new UserOfficialBot();
    OfficialDirectService service;

    @BeforeEach
    void setup() {
        bot.setUserId(7L);
        bot.setAppId("app");
        when(bots.active()).thenReturn(Optional.of(bot));
        when(gateway.connected(7L, "app")).thenReturn(true);
        when(gateway.postDirect(any(), eq(false), any())).thenReturn("out1", "out2", "out3");
        var limiter = mock(RateLimiterService.class);
        when(limiter.isAllowed(anyString(), anyInt(), anyInt())).thenReturn(true);
        service = new OfficialDirectService(dialogs, messages, bots, gateway, new OfficialReplySequencer(),
                new OfficialDirectContent(json, "tpl", "keys"), chat, limiter, Runnable::run);
    }

    ObjectNode event(String id, String text) {
        var node = json.createObjectNode().put("id", id).put("content", text).put("timestamp", Instant.now().toString());
        node.putObject("author").put("user_openid", "peer");
        return node;
    }

    long ingest(ObjectNode node) {
        service.receive(7L, "app", node);
        return service.inbox(7L, 0).contacts().get(0).id();
    }

    @Test
    void isolatedDeduplicatedAndPrivateByDefault() {
        var node = event("m", "hello");
        node.putArray("attachments").addObject().put("url", "https://example.com/file");
        long id = ingest(node);
        ingest(node);
        assertEquals(1, messages.count());
        assertEquals("", service.history(7L, id, null).items().get(0).attachments().get(0).path("url").asText());
        verifyNoInteractions(chat);
        verify(gateway, never()).postDirect(any(), anyBoolean(), any());
        assertThrows(BizException.class, () -> service.history(8L, id, null));
        bot.setAppId("other");
        assertEquals(0, service.inbox(7L, 0).total());
        assertThrows(BizException.class, () -> service.manual(7L, id, "hello", false, null, true));
    }

    @Test
    void autoRepliesUseOriginalMessageAndRespectRevocation() {
        long id = ingest(event("m1", "test"));
        service.setAutoReply(7L, id, true);
        ingest(event("m2", "/帮助"));
        verify(gateway).postDirect(any(), eq(false), argThat(b -> b.path("msg_type").asInt() == 2
                && b.path("keyboard").path("id").asText().equals("keys") && b.path("msg_id").asText().equals("m2")));
        verifyNoInteractions(chat);
        when(chat.chat(any())).thenReturn(new ChatReply("answer", null, null, null));
        ingest(event("m3", "/ai question"));
        ingest(event("m3", "/ai question"));
        verify(chat).chat(argThat(req -> req.text().equals("question") && req.conversationId().equals("qqai-c2c-" + id)));
        verify(gateway).postDirect(any(), eq(false), argThat(b -> b.path("content").asText().equals("answer")
                && b.path("msg_id").asText().equals("m3") && b.path("msg_seq").asInt() == 1));
        when(chat.chat(any())).thenAnswer(call -> {
            service.setAutoReply(7L, id, false);
            return new ChatReply("cancelled", null, null, null);
        });
        ingest(event("m4", "stop"));
        verify(gateway, times(2)).postDirect(any(), anyBoolean(), any());
    }

    @Test
    void expiredNeverBecomesActiveUnlessExplicitlyRequested() {
        long id = ingest(event("old", "text").put("timestamp", Instant.now().minusSeconds(3601).toString()));
        assertThrows(BizException.class, () -> service.manual(7L, id, "late", false, null, false));
        verify(gateway, never()).postDirect(any(), anyBoolean(), any());
        service.manual(7L, id, "manual", false, null, true);
        verify(gateway).postDirect(any(), eq(false), argThat(b -> !b.has("msg_id") && !b.has("msg_seq")));
        assertEquals(0, new OfficialDirectContent(json, "", "").text("", true).body().path("msg_type").asInt());
    }

    @Test
    void webHistoryDraftAndUploadRoundTrip() throws Exception {
        long id = ingest(event("in", "hello"));
        var security = mock(SecurityHelper.class);
        when(security.getCurrentUserId()).thenReturn(7L);
        var mvc = MockMvcBuilders.standaloneSetup(new OfficialDirectController(security, service)).build();
        String path = "/api/user/official-bot/direct/" + id;
        when(chat.chat(any())).thenReturn(new ChatReply("draft", null, null, null));
        mvc.perform(post(path + "/draft")).andExpect(jsonPath("$.data.text").value("draft"));
        verify(gateway, never()).postDirect(any(), anyBoolean(), any());
        when(gateway.postDirect(any(), eq(true), any())).thenReturn("file-info");
        var file = new MockMultipartFile("file", "a.png", "image/png", new byte[]{1,2,3});
        mvc.perform(multipart(path + "/media").file(file)).andExpect(jsonPath("$.data").value(true));
        verify(gateway).postDirect(any(), eq(true), argThat(b -> b.path("file_type").asInt() == 1
                && !b.path("srv_send_msg").asBoolean() && b.path("file_data").asText().equals("AQID")));
        verify(gateway).postDirect(any(), eq(false), argThat(b -> b.path("msg_type").asInt() == 7
                && b.path("media").path("file_info").asText().equals("file-info") && b.path("msg_seq").asInt() == 1));
        mvc.perform(post(path + "/messages").contentType("application/json").content("{\"text\":\"ok\"}"))
                .andExpect(jsonPath("$.data").value(true));
        verify(gateway).postDirect(any(), eq(false), argThat(b -> b.path("msg_seq").asInt() == 2));
        mvc.perform(get(path)).andExpect(jsonPath("$.data.items[0].text").value("ok"))
                .andExpect(jsonPath("$.data.items[1].attachments[0].name").value("a.png"))
                .andExpect(jsonPath("$.data.items[2].outbound").value(false));
    }
}
