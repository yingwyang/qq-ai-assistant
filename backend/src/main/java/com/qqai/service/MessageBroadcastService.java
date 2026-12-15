package com.qqai.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.qqai.dto.webhook.BroadcastPayload;
import com.qqai.entity.Message;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.util.HashMap;
import java.util.Map;

/**
 * 消息广播服务
 *
 * 改造后通过 Redis Pub/Sub（多实例）中转广播，Redis 不可用时回退 RabbitMQ Fanout：
 *  1. 将消息序列化为 JSON（含 type / groupId / message）
 *  2. 启用 Redis 时 WebSocketBroadcastRelay 发到 qqai:ws:broadcast 并直接本机投递，
 *     各实例的 RedisMessageListenerContainer 收到后在本机投递（忽略自身 origin）
 *  3. Redis 关闭/发布失败时仍封装为 BroadcastPayload 投递到 qqai.broadcast (Fanout)，
 *     BroadcastConsumer 消费后调 FrontendMessageWebSocketHandler.broadcastToGroup
 *
 * 解耦后广播变为异步，调用方（saveMessage / Consumer 等）不再阻塞等待 WebSocket 推送。
 */
@Service
public class MessageBroadcastService {

    private static final Logger log = LoggerFactory.getLogger(MessageBroadcastService.class);

    @Autowired
    private MessageQueueService messageQueueService;

    /** 可选：Redis Pub/Sub 中继（app.redis.enabled=false 或单测无此 bean 时为 null → 回退 RabbitMQ）。 */
    @Autowired(required = false)
    private WebSocketBroadcastRelay webSocketBroadcastRelay;

    private final ObjectMapper objectMapper = new ObjectMapper().registerModule(new JavaTimeModule());

    public void broadcastNewMessage(Message message) {
        broadcast(message.getGroupId(), "new_message", message);
    }

    public void broadcastMessageUpdate(Message message) {
        broadcast(message.getGroupId(), "message_update", message);
    }

    /** Redis 中继异常也不能阻断广播：返回 false 后由调用方回退 RabbitMQ。 */
    private boolean tryRedisBroadcast(String groupId, String json) {
        if (webSocketBroadcastRelay == null) {
            return false;
        }
        try {
            return webSocketBroadcastRelay.tryPublish(groupId, json);
        } catch (Exception e) {
            log.warn("Redis WebSocket 广播异常，回退 RabbitMQ: {}", e.getMessage());
            return false;
        }
    }

    private void broadcast(String groupId, String type, Message message) {
        if (groupId == null || groupId.isEmpty()) {
            return;
        }
        try {
            Map<String, Object> payload = new HashMap<>();
            payload.put("type", type);
            payload.put("groupId", groupId);
            payload.put("message", message);
            String json = objectMapper.writeValueAsString(payload);

            // Redis 启用且发布成功时走 Pub/Sub（跨实例）；否则回退 RabbitMQ Fanout 旧路径
            if (tryRedisBroadcast(groupId, json)) {
                return;
            }
            messageQueueService.sendBroadcast(new BroadcastPayload(groupId, json));
        } catch (Exception e) {
            log.warn("广播消息失败: {}", e.getMessage());
        }
    }
}
