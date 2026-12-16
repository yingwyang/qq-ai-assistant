package com.qqai.im.official;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 官方机器人本地消息策略：提前判定被动回复窗口，并对主动消息做本地频控预留。
 *
 * <p>官方错误码仍是最终依据；本地建模用于避免明知会失败的请求、减少接口报错，
 * 并在网页发送失败时给出可操作的原因。规则默认值来自 QQ 官方《消息收发概述》：
 * 群聊被动回复 60 分钟、每条源消息最多 5 次（次数由 {@link OfficialReplySequencer} 管）；
 * 主动消息 Bot 维度 30 条/分（未认证保守值）、单群 20 条/分、单群 1000 条/日。
 * 均可用 {@code official.messaging.*} 覆盖。</p>
 */
@Component
public class OfficialMessagingPolicy {

    public static final long MINUTE_MS = 60_000L;
    private static final ZoneId OFFICIAL_ZONE = ZoneId.of("Asia/Shanghai");
    private static final int MAX_INBOUND_ENTRIES = 10_000;

    private final Clock clock;
    private final long passiveWindowMinutes;
    private final long passiveWindowMs;
    private final int activeBotPerMinute;
    private final int activeGroupPerMinute;
    private final int activeGroupPerDay;

    /** 源消息首次被网关观察/入库的毫秒时间戳；重复事件保留最早时间，避免窗口被续期。 */
    private final Map<String, Long> inboundAt = new ConcurrentHashMap<>();

    private final Object activeLock = new Object();
    private final Deque<Long> activeBotWindow = new ArrayDeque<>();
    private final Map<String, Deque<Long>> activeGroupWindow = new ConcurrentHashMap<>();
    private final Map<String, Integer> activeDayCounts = new HashMap<>();
    private LocalDate activeDay;

    @Autowired
    public OfficialMessagingPolicy(
            @Value("${official.messaging.passive-window-minutes:60}") long passiveWindowMinutes,
            @Value("${official.messaging.active-bot-per-minute:30}") int activeBotPerMinute,
            @Value("${official.messaging.active-group-per-minute:20}") int activeGroupPerMinute,
            @Value("${official.messaging.active-group-per-day:1000}") int activeGroupPerDay) {
        this(Clock.systemUTC(), passiveWindowMinutes, activeBotPerMinute, activeGroupPerMinute, activeGroupPerDay);
    }

    /** 测试可注入可控时钟的构造器。 */
    public OfficialMessagingPolicy(Clock clock, long passiveWindowMinutes,
                                   int activeBotPerMinute, int activeGroupPerMinute, int activeGroupPerDay) {
        this.clock = clock == null ? Clock.systemUTC() : clock;
        this.passiveWindowMinutes = Math.max(1, passiveWindowMinutes);
        this.passiveWindowMs = this.passiveWindowMinutes * MINUTE_MS;
        this.activeBotPerMinute = Math.max(1, activeBotPerMinute);
        this.activeGroupPerMinute = Math.max(1, activeGroupPerMinute);
        this.activeGroupPerDay = Math.max(1, activeGroupPerDay);
    }

    /** 网关收到群消息事件时记录首次观察时间。 */
    public void recordInbound(String groupId, String messageId) {
        recordInboundAt(groupId, messageId, clock.millis());
    }

    void recordInboundAt(String groupId, String messageId, long epochMs) {
        if (isBlank(groupId) || isBlank(messageId) || epochMs <= 0) return;
        String key = key(groupId, messageId);
        inboundAt.merge(key, epochMs, (oldValue, newValue) -> Math.min(oldValue, newValue));
        if (inboundAt.size() > MAX_INBOUND_ENTRIES) {
            long cutoff = clock.millis() - passiveWindowMs;
            inboundAt.entrySet().removeIf(e -> e.getValue() < cutoff);
        }
    }

    Long inboundAt(String groupId, String messageId) {
        if (isBlank(groupId) || isBlank(messageId)) return null;
        return inboundAt.get(key(groupId, messageId));
    }

    /**
     * 被动回复窗口校验；返回 null 表示尚未过期，否则返回用户可读原因。
     * 未观察到源消息时间时同样拒绝，避免把未知时间误当有效去调用官方接口。
     */
    public String passiveReplyBlockedReason(String groupId, String messageId) {
        Long receivedAt = inboundAt(groupId, messageId);
        if (receivedAt == null) {
            return "未找到源消息的接收时间，无法确认官方被动回复仍有效，请等待成员重新发言";
        }
        long ageMs = clock.millis() - receivedAt;
        if (ageMs > passiveWindowMs) {
            return "官方被动回复窗口已过（源消息接收超过 " + passiveWindowMinutes
                    + " 分钟），请等待群成员重新发言";
        }
        return null;
    }

    /** 只读预检主动消息本地额度，不占用额度；真正发送前由 {@link #tryAcquireActive(String)} 再检查并占用。 */
    public String activeMessageBlockedReason(String groupId) {
        if (isBlank(groupId)) return "目标群为空";
        synchronized (activeLock) {
            return activeBlockedReason(groupId, clock.millis());
        }
    }

    /** 占用一次主动消息本地额度；被拒绝时不改变任何计数。 */
    public ActiveDecision tryAcquireActive(String groupId) {
        if (isBlank(groupId)) return new ActiveDecision(false, "目标群为空");
        synchronized (activeLock) {
            long now = clock.millis();
            String blocked = activeBlockedReason(groupId, now);
            if (blocked != null) return new ActiveDecision(false, blocked);
            activeBotWindow.addLast(now);
            activeGroupWindow.computeIfAbsent(groupId, k -> new ArrayDeque<>()).addLast(now);
            activeDayCounts.merge(groupId, 1, Integer::sum);
            return new ActiveDecision(true, null);
        }
    }

    private String activeBlockedReason(String groupId, long now) {
        long cutoff = now - MINUTE_MS;
        prune(activeBotWindow, cutoff);
        Deque<Long> groupWindow = activeGroupWindow.computeIfAbsent(groupId, k -> new ArrayDeque<>());
        prune(groupWindow, cutoff);
        LocalDate today = LocalDate.now(clock.withZone(OFFICIAL_ZONE));
        if (activeDay == null || !today.equals(activeDay)) {
            activeDay = today;
            activeDayCounts.clear();
        }
        int todayCount = activeDayCounts.getOrDefault(groupId, 0);
        if (todayCount >= activeGroupPerDay) {
            return "官方主动消息已达本群今日本地上限（" + activeGroupPerDay + " 条），请等待群成员发言后回复";
        }
        if (activeBotWindow.size() >= activeBotPerMinute) {
            return "官方主动消息已达 Bot 每分钟本地上限（" + activeBotPerMinute + " 条），请稍后重试或等待成员发言";
        }
        if (groupWindow.size() >= activeGroupPerMinute) {
            return "官方主动消息已达本群每分钟本地上限（" + activeGroupPerMinute + " 条），请稍后重试或等待成员发言";
        }
        return null;
    }

    private static void prune(Deque<Long> window, long cutoff) {
        while (!window.isEmpty() && window.peekFirst() <= cutoff) {
            window.pollFirst();
        }
    }

    private static String key(String groupId, String messageId) {
        return groupId + ":" + messageId;
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    public record ActiveDecision(boolean allowed, String reason) {
    }
}
