package com.qqai.im.official;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.UUID;

/** 仅保留当前网关实例实际发出的网页文字回执。网页不能指定任意 QQ 消息 ID。 */
@Service
public class OfficialTextRecallService {
    private static final Duration WINDOW = Duration.ofSeconds(60);
    private final OfficialBotGateway gateway;
    private final Cache<Key, String> sent = Caffeine.newBuilder()
            .maximumSize(4096).expireAfterWrite(WINDOW).build();

    private record Key(Long userId, String groupId, String receipt) {}
    public record Receipt(String id, long validForSeconds) {}
    public enum Result { RECALLED, UNAVAILABLE, UNCONFIRMED }

    public OfficialTextRecallService(OfficialBotGateway gateway) {
        this.gateway = gateway;
    }

    public Receipt register(Long userId, String groupId, String sentId) {
        if (userId == null || !validSegment(groupId) || !validSegment(sentId)) return null;
        String id = UUID.randomUUID().toString();
        sent.put(new Key(userId, groupId, id), sentId);
        return new Receipt(id, WINDOW.toSeconds());
    }

    private static boolean validSegment(String value) {
        return value != null && !value.isBlank() && !value.equals(".") && !value.equals("..");
    }

    public Result recall(Long userId, String groupId, String receipt) {
        if (userId == null || receipt == null || receipt.length() != 36) return Result.UNAVAILABLE;
        // 原子领取，同一条回执的重复点击只允许一次平台请求，避免超时后盲目重发。
        String sentId = sent.asMap().remove(new Key(userId, groupId, receipt));
        if (sentId == null) return Result.UNAVAILABLE;
        return gateway.recallGroupText(groupId, sentId) ? Result.RECALLED : Result.UNCONFIRMED;
    }
}
