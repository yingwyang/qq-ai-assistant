package com.qqai.im.official;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/** 官方被动窗口与主动频控本地模型：边界、去重、滑动窗口与跨日重置。 */
class OfficialMessagingPolicyTest {

    private static final Instant T0 = Instant.parse("2026-12-16T00:00:00Z");

    @Test
    @DisplayName("被动回复：窗口内放行，恰好 60 分钟仍有效，超过 1ms 拒绝")
    void passiveWindowBoundary() {
        MutableClock clock = new MutableClock(T0);
        OfficialMessagingPolicy policy = new OfficialMessagingPolicy(clock, 60, 30, 20, 1000);
        policy.recordInboundAt("G1", "M1", clock.millis());

        clock.advanceMinutes(59);
        assertNull(policy.passiveReplyBlockedReason("G1", "M1"));
        clock.advanceMinutes(1);
        assertNull(policy.passiveReplyBlockedReason("G1", "M1"));
        clock.advanceMillis(1);
        String reason = policy.passiveReplyBlockedReason("G1", "M1");
        assertNotNull(reason);
        assertTrue(reason.contains("60 分钟"));
    }

    @Test
    @DisplayName("被动回复：重复事件不延长窗口（保留最早接收时间）")
    void duplicateInboundDoesNotExtendWindow() {
        MutableClock clock = new MutableClock(T0);
        OfficialMessagingPolicy policy = new OfficialMessagingPolicy(clock, 60, 30, 20, 1000);
        policy.recordInboundAt("G1", "M1", clock.millis());
        clock.advanceMinutes(10);
        policy.recordInboundAt("G1", "M1", clock.millis());
        assertEquals(T0.toEpochMilli(), policy.inboundAt("G1", "M1"));

        clock.advanceMinutes(51);
        assertNotNull(policy.passiveReplyBlockedReason("G1", "M1"));
    }

    @Test
    @DisplayName("被动回复：未知源消息时间直接拒绝，不能误当有效")
    void unknownInboundIsRejected() {
        OfficialMessagingPolicy policy = new OfficialMessagingPolicy(new MutableClock(T0), 60, 30, 20, 1000);
        String reason = policy.passiveReplyBlockedReason("G1", "never-seen");
        assertNotNull(reason);
        assertTrue(reason.contains("未找到源消息"));
    }

    @Test
    @DisplayName("主动消息：单群每分钟滑动窗口，到界拒绝且不改变计数，过期恢复")
    void activeGroupPerMinuteSlidingWindow() {
        MutableClock clock = new MutableClock(T0);
        OfficialMessagingPolicy policy = new OfficialMessagingPolicy(clock, 60, 30, 2, 1000);

        assertTrue(policy.tryAcquireActive("G1").allowed());
        clock.advanceMillis(1000);
        assertTrue(policy.tryAcquireActive("G1").allowed());
        OfficialMessagingPolicy.ActiveDecision denied = policy.tryAcquireActive("G1");
        assertFalse(denied.allowed());
        assertTrue(denied.reason().contains("每分钟"));
        assertNotNull(policy.activeMessageBlockedReason("G1"));

        clock.advanceMillis(59_001);
        assertNull(policy.activeMessageBlockedReason("G1"));
        assertTrue(policy.tryAcquireActive("G1").allowed());
    }

    @Test
    @DisplayName("主动消息：Bot 每分钟额度跨群共享")
    void activeBotPerMinuteSpansGroups() {
        MutableClock clock = new MutableClock(T0);
        OfficialMessagingPolicy policy = new OfficialMessagingPolicy(clock, 60, 2, 10, 1000);
        assertTrue(policy.tryAcquireActive("G1").allowed());
        assertTrue(policy.tryAcquireActive("G2").allowed());
        OfficialMessagingPolicy.ActiveDecision denied = policy.tryAcquireActive("G3");
        assertFalse(denied.allowed());
        assertTrue(denied.reason().contains("Bot 每分钟"));

        clock.advanceMillis(OfficialMessagingPolicy.MINUTE_MS + 1);
        assertTrue(policy.tryAcquireActive("G3").allowed());
    }

    @Test
    @DisplayName("主动消息：单群每日额度按上海时区自然日重置")
    void activeDailyLimitResetsOnShanghaiDay() {
        MutableClock clock = new MutableClock(Instant.parse("2026-12-16T15:59:00Z")); // 上海 23:59
        OfficialMessagingPolicy policy = new OfficialMessagingPolicy(clock, 60, 100, 100, 2);
        assertTrue(policy.tryAcquireActive("G1").allowed());
        assertTrue(policy.tryAcquireActive("G1").allowed());
        OfficialMessagingPolicy.ActiveDecision denied = policy.tryAcquireActive("G1");
        assertFalse(denied.allowed());
        assertTrue(denied.reason().contains("今日本地上限"));

        clock.advanceMinutes(2); // 上海次日 00:01
        assertTrue(policy.tryAcquireActive("G1").allowed());
        assertTrue(policy.tryAcquireActive("G2").allowed());
    }

    @Test
    @DisplayName("主动消息：只读预检不占用额度")
    void peekDoesNotConsumeQuota() {
        OfficialMessagingPolicy policy = new OfficialMessagingPolicy(new MutableClock(T0), 60, 30, 1, 1000);
        assertNull(policy.activeMessageBlockedReason("G1"));
        assertNull(policy.activeMessageBlockedReason("G1"));
        assertTrue(policy.tryAcquireActive("G1").allowed());
        assertNotNull(policy.activeMessageBlockedReason("G1"));
    }

    private static final class MutableClock extends Clock {
        private final AtomicReference<Instant> now;
        private final ZoneId zone;

        private MutableClock(Instant start) {
            this(new AtomicReference<>(start), ZoneOffset.UTC);
        }

        private MutableClock(AtomicReference<Instant> now, ZoneId zone) {
            this.now = now;
            this.zone = zone;
        }

        void advanceMinutes(long minutes) {
            advanceMillis(minutes * 60_000L);
        }

        void advanceMillis(long millis) {
            now.updateAndGet(value -> value.plusMillis(millis));
        }

        @Override
        public ZoneId getZone() {
            return zone;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return new MutableClock(now, zone);
        }

        @Override
        public Instant instant() {
            return now.get();
        }
    }
}
