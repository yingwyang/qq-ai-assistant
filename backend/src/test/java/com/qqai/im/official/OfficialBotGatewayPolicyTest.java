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
        when(response.body()).thenReturn("{}");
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
        ReflectionTestUtils.setField(gateway, "http", http);
        ReflectionTestUtils.setField(gateway, "accessToken", "fixture-token");
        ReflectionTestUtils.setField(gateway, "tokenExpiresAtMs", System.currentTimeMillis() + 3_600_000L);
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
