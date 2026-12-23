package com.qqai.im.official;

import com.qqai.entity.Message;
import com.qqai.service.GroupService;
import com.qqai.service.MessageService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.test.util.ReflectionTestUtils;

import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

/**
 * 网关层本地准入：不访问真实 QQ 平台，用 mock HttpClient 验证到期/超配额时不会发 HTTP。
 */
class OfficialBotGatewayPolicyTest {

    private MutableClock clock;
    private OfficialMessagingPolicy policy;
    private HttpClient http;
    private HttpResponse<String> response;
    private MessageService messageService;
    private OfficialBotGateway gateway;

    @BeforeEach
    @SuppressWarnings({"unchecked", "rawtypes"})
    void setUp() throws Exception {
        clock = new MutableClock(Instant.parse("2026-12-16T00:00:00Z"));
        policy = new OfficialMessagingPolicy(clock, 60, 30, 20, 1000);
        http = mock(HttpClient.class);
        response = mock(HttpResponse.class);
        when(response.statusCode()).thenReturn(200);
        when(response.body()).thenReturn("{\"id\":\"sent\"}");
        doReturn(response).when(http).send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class));

        messageService = mock(MessageService.class);
        when(messageService.findByGroupIdAndMessageId(anyString(), anyString())).thenReturn(Optional.empty());
        ObjectProvider<MessageService> messageProvider = mock(ObjectProvider.class);
        when(messageProvider.getIfAvailable()).thenReturn(messageService);
        ObjectProvider<GroupService> groupProvider = mock(ObjectProvider.class);

        gateway = new OfficialBotGateway(
                mock(com.qqai.service.ImChannelService.class),
                mock(com.qqai.service.UserOfficialBotService.class),
                mock(OfficialMessageIngestService.class),
                mock(OfficialBotIdentity.class),
                mock(com.qqai.service.OfficialBindingService.class),
                groupProvider,
                policy,
                messageProvider);
        ReflectionTestUtils.setField(gateway, "online", true);
        ReflectionTestUtils.setField(gateway, "running", true);
        ReflectionTestUtils.setField(gateway, "http", http);
        ReflectionTestUtils.setField(gateway, "accessToken", "fixture-token");
        ReflectionTestUtils.setField(gateway, "tokenExpiresAtMs", System.currentTimeMillis() + 3_600_000L);
    }

    @Test
    @SuppressWarnings("unchecked")
    void privateDispatchAndDeliveryRequireMatchingBotAndReceipt() throws Exception {
        var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        var direct = mock(OfficialDirectService.class);
        ObjectProvider<OfficialDirectService> provider = mock(ObjectProvider.class);
        when(provider.getObject()).thenReturn(direct);
        ReflectionTestUtils.setField(gateway, "ownerId", 9L);
        ReflectionTestUtils.setField(gateway, "appId", "app");
        ReflectionTestUtils.setField(gateway, "direct", provider);
        var event = mapper.createObjectNode().put("op", 0).put("t", "C2C_MESSAGE_CREATE");
        var data = event.putObject("d").put("id", "src");
        ReflectionTestUtils.invokeMethod(gateway, "handlePayload", event);
        verify(direct).receive(9L, "app", data);
        var dialog = new OfficialDialog(9L, "app", "peer", 0);
        when(response.body()).thenReturn("{\"file_info\":\"file\"}", "{\"id\":\"sent\"}", "{\"code\":1,\"id\":\"bad\"}");
        assertEquals("file", gateway.postDirect(dialog, true, data));
        assertEquals("sent", gateway.postDirect(dialog, false, data));
        verify(http).send(argThat((HttpRequest r) -> r.uri().getPath().equals("/v2/users/peer/files")), any());
        verify(http).send(argThat((HttpRequest r) -> r.uri().getPath().equals("/v2/users/peer/messages")), any());
        assertThrows(com.qqai.exception.BizException.class, () -> gateway.postDirect(dialog, false, data));
        dialog.ownerId = 10L;
        assertThrows(com.qqai.exception.BizException.class, () -> gateway.postDirect(dialog, false, data));
        verify(http, times(3)).send(any(HttpRequest.class), any());
    }

    @Test
    void changedBotCannotKeepSendingOrAcceptLateReady() {
        gateway.stopIfBotChanged();
        var late = new com.fasterxml.jackson.databind.ObjectMapper().createObjectNode().put("op", 0).put("t", "RESUMED");
        ReflectionTestUtils.invokeMethod(gateway, "handlePayload", late);
        assertFalse(gateway.isOnline());
        assertFalse(gateway.sendGroupMessage("G1", "hello"));
    }

    @Test
    void missingMediaReceiptAndTextPermissionAreActionable() {
        when(response.body()).thenReturn("{}", "{\"code\":40034105}", "{\"id\":\"media\"}");
        when(response.statusCode()).thenReturn(200, 403, 200);
        var error = assertThrows(com.qqai.exception.BizException.class, () -> gateway.sendGroupMedia("G1", "fi", null, 1));
        assertTrue(error.getMessage().contains("核实"));
        var result = gateway.sendGroupTextWithReceipt("G1", "hi", null, 1);
        assertFalse(result.success());
        assertTrue(result.errorMessage().contains("40034105"));
        assertTrue(gateway.sendGroupMedia("G1", "fi", null, 1));
    }

    @Test
    void mediaErrorsExplainPermissionAndRejectFailedHttpResponses() {
        when(response.body()).thenReturn("{\"err_code\":40034105}", "{}", "{\"code\":1}");
        when(response.statusCode()).thenReturn(403, 500, 200);
        var error = assertThrows(com.qqai.exception.BizException.class, () -> gateway.sendGroupMedia("G1", "fi", null, 1));
        assertTrue(error.getMessage().contains("群主"));
        assertFalse(gateway.sendGroupMedia("G1", "fi", null, 1));
        assertFalse(gateway.sendGroupMedia("G1", "fi", null, 1));
    }

    @Test
    void passiveTextReceiptUsesOutboundIdOnly() {
        policy.recordInboundAt("G1", "src", clock.millis());
        when(response.body()).thenReturn("{\"id\":\"out-1\"}", "{\"timestamp\":1}", "{}");
        var sent = gateway.sendGroupTextWithReceipt("G1", "hi", "src", 1);
        assertTrue(sent.success());
        assertEquals("out-1", sent.messageId());
        var missing = gateway.sendGroupTextWithReceipt("G1", "hi", "src", 2);
        assertTrue(missing.success());
        assertNull(missing.messageId());
        assertFalse(gateway.sendGroupTextWithReceipt("G1", "hi", "src", 3).success());
    }

    @Test
    void recallOnlyAcceptsConfirmedDeletionAndEncodesTheMessageId() throws Exception {
        when(response.statusCode()).thenReturn(204, 403);
        assertTrue(gateway.recallGroupText("G1", "out/1"));
        verify(http).send(argThat((HttpRequest r) -> r.method().equals("DELETE")
                        && r.uri().getRawPath().equals("/v2/groups/G1/messages/out%2F1")),
                any(HttpResponse.BodyHandler.class));
        assertFalse(gateway.recallGroupText("G1", "out/2"));
    }

    @Test
    void validPassiveReplyWithinWindowCallsHttpOnce() throws Exception {
        policy.recordInboundAt("G1", "M1", clock.millis());
        assertTrue(gateway.sendGroupMessage("G1", "hi", "M1", 1));
        verify(http, times(1)).send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class));
    }

    @Test
    void expiredPassiveReplyIsRejectedBeforeHttp() {
        policy.recordInboundAt("G1", "M1", clock.millis());
        clock.advanceMinutes(61);
        assertFalse(gateway.sendGroupMessage("G1", "late", "M1", 2));
        assertFalse(gateway.sendGroupMedia("G1", "file-info", "M1", 3));
        verifyNoInteractions(http);
    }

    @Test
    void passiveWindowFallsBackToPersistedReceiptAfterRestart() {
        policy = new OfficialMessagingPolicy(clock, 60, 30, 20, 1000);
        ReflectionTestUtils.setField(gateway, "messagingPolicy", policy);
        Message old = new Message();
        old.setServerRecvMs(clock.millis() - 61 * 60_000L);
        when(messageService.findByGroupIdAndMessageId("G1", "M-old")).thenReturn(Optional.of(old));

        assertFalse(gateway.sendGroupMessage("G1", "late", "M-old", 1));
        verifyNoInteractions(http);
    }

    @Test
    void activeMessageOverLocalQuotaIsRejectedBeforeHttp() throws Exception {
        policy = new OfficialMessagingPolicy(clock, 60, 30, 1, 1000);
        ReflectionTestUtils.setField(gateway, "messagingPolicy", policy);
        assertTrue(gateway.sendGroupMessage("G1", "first active"));
        assertFalse(gateway.sendGroupMessage("G1", "second active"));
        verify(http, times(1)).send(any(HttpRequest.class), any(HttpResponse.BodyHandler.class));
    }

    private static final class MutableClock extends Clock {
        private final AtomicReference<Instant> now;

        private MutableClock(Instant start) {
            this.now = new AtomicReference<>(start);
        }

        void advanceMinutes(long minutes) {
            now.updateAndGet(value -> value.plusSeconds(minutes * 60));
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return Clock.fixed(now.get(), zone);
        }

        @Override
        public Instant instant() {
            return now.get();
        }
    }
}
