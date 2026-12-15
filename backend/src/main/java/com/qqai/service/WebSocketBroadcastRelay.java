package com.qqai.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.qqai.websocket.FrontendMessageWebSocketHandler;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 前端消息 WebSocket 的跨实例广播中继。
 *
 * <p>原 RabbitMQ 广播队列（broadcast.queue）只有一个队列，多实例下每条广播只会被其中一个
 * 实例消费，其他实例上的浏览器收不到推送。启用 Redis 时改为 Redis Pub/Sub：</p>
 * <ol>
 *   <li>发布：把 envelope（origin / groupId / payload）发到 {@link #CHANNEL}，并**直接**在本机投递一次
 *       （不依赖本机订阅回环，避免订阅尚未就绪时本机漏推）；</li>
 *   <li>订阅：本实例收到消息后，若 origin 是自己则忽略（本机已直接投递），否则在本机投递；</li>
 *   <li>回退：Redis 关闭或发布失败时 {@link #tryPublish} 返回 false，调用方继续走 RabbitMQ 旧路径。</li>
 * </ol>
 * <p>投递语义仍是尽力而为（WebSocket 客户端随时可能断开），不重试、不保证送达。</p>
 */
@Service
public class WebSocketBroadcastRelay {

    private static final Logger log = LoggerFactory.getLogger(WebSocketBroadcastRelay.class);

    /** Redis Pub/Sub 频道名 */
    public static final String CHANNEL = "qqai:ws:broadcast";

    private final StringRedisTemplate redis;
    private final boolean redisEnabled;
    private final FrontendMessageWebSocketHandler handler;
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final String instanceId = UUID.randomUUID().toString();
    private final AtomicLong lastRedisWarnAt = new AtomicLong();

    @Autowired
    public WebSocketBroadcastRelay(StringRedisTemplate redis,
                                   @Value("${app.redis.enabled:true}") boolean redisEnabled,
                                   FrontendMessageWebSocketHandler handler) {
        this.redis = redis;
        this.redisEnabled = redisEnabled;
        this.handler = handler;
    }

    /**
     * 尝试通过 Redis 广播（本机直接投递 + 其他实例经订阅投递）。
     *
     * @return true 表示 Redis 路径已接管（成功发布且已在本机投递）；false 表示未启用或发布失败，
     *         调用方应回退现有 RabbitMQ 路径
     */
    public boolean tryPublish(String groupId, String payloadJson) {
        if (redis == null || !redisEnabled) {
            return false;
        }
        try {
            Map<String, Object> envelope = new LinkedHashMap<>();
            envelope.put("origin", instanceId);
            envelope.put("groupId", groupId);
            envelope.put("payload", payloadJson);
            redis.convertAndSend(CHANNEL, objectMapper.writeValueAsString(envelope));
        } catch (Exception e) {
            warnRedis("Redis WebSocket 广播发布失败，回退 RabbitMQ: " + e.getMessage());
            return false;
        }
        deliverLocal(groupId, payloadJson);
        return true;
    }

    /** Redis 订阅回调：只投递来自其他实例的消息（本机已由 tryPublish 直接投递）。 */
    public void onRedisMessage(String envelopeJson) {
        try {
            JsonNode node = objectMapper.readTree(envelopeJson);
            if (instanceId.equals(node.path("origin").asText(""))) {
                return;
            }
            String groupId = node.path("groupId").asText("");
            String payload = node.path("payload").asText("");
            if (groupId.isEmpty() || payload.isEmpty()) {
                return;
            }
            deliverLocal(groupId, payload);
        } catch (Exception e) {
            log.warn("解析 Redis WebSocket 广播失败: {}", e.getMessage());
        }
    }

    private void deliverLocal(String groupId, String payloadJson) {
        try {
            handler.broadcastToGroup(groupId, payloadJson);
        } catch (Exception e) {
            log.warn("本机 WebSocket 广播失败: groupId={}, error={}", groupId, e.getMessage());
        }
    }

    /** 供测试断言 origin 使用。 */
    String instanceId() {
        return instanceId;
    }

    private void warnRedis(String message) {
        long now = System.currentTimeMillis();
        long last = lastRedisWarnAt.get();
        if (now - last > 60_000L && lastRedisWarnAt.compareAndSet(last, now)) {
            log.warn(message);
        }
    }
}
