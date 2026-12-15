package com.qqai.config;

import com.qqai.service.WebSocketBroadcastRelay;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 惰性启动 Redis WebSocket 广播订阅（频道 {@link WebSocketBroadcastRelay#CHANNEL}）。
 *
 * <p>为什么手动创建并启动 {@link RedisMessageListenerContainer}：Spring Data Redis 的
 * {@code start()} 在 Redis 不可达时会直接抛 {@code RedisConnectionFailureException}，
 * 若把它注册成随上下文自动启动的 bean，会拖垮整个应用，违背“Redis 是可选共享层、
 * 故障时回退内存/RabbitMQ”的设计。这里在应用就绪后尝试启动，失败只记告警并每 15 秒重试；
 * 启动成功后由容器自身负责断线重连。</p>
 *
 * <p>启动失败期间本机仍可通过 {@code tryPublish} 直接投递本机浏览器；其他实例收不到本实例广播，
 * 且发布失败会回退 RabbitMQ。Redis 恢复后订阅自动建立。</p>
 */
@Component
@ConditionalOnProperty(name = "app.redis.enabled", havingValue = "true", matchIfMissing = true)
public class RedisBroadcastSubscriber {

    private static final Logger log = LoggerFactory.getLogger(RedisBroadcastSubscriber.class);

    private final RedisMessageListenerContainer container;
    private final AtomicLong lastWarnAt = new AtomicLong();

    @Autowired
    public RedisBroadcastSubscriber(RedisConnectionFactory connectionFactory,
                                    WebSocketBroadcastRelay relay) {
        this.container = new RedisMessageListenerContainer();
        this.container.setConnectionFactory(connectionFactory);
        this.container.addMessageListener(
                (message, pattern) -> relay.onRedisMessage(new String(message.getBody(), StandardCharsets.UTF_8)),
                new ChannelTopic(WebSocketBroadcastRelay.CHANNEL));
        // 手动 new 的容器不会经过 Spring 生命周期：必须显式 afterPropertiesSet() 才会创建 Subscriber
        this.container.afterPropertiesSet();
    }

    @EventListener(ApplicationReadyEvent.class)
    public void onReady() {
        tryStart();
    }

    /** Redis 离线时启动阶段会失败；应用就绪后每 15 秒重试，直到订阅成功。 */
    @Scheduled(fixedDelay = 15_000L, initialDelay = 15_000L)
    public void retryUntilStarted() {
        if (!container.isRunning()) {
            tryStart();
        }
    }

    private void tryStart() {
        if (container.isRunning()) {
            return;
        }
        try {
            container.start();
            log.info("Redis WebSocket 广播订阅已启动（频道 {}）", WebSocketBroadcastRelay.CHANNEL);
        } catch (Exception e) {
            // start() 先置 started=true 再尝试连接，失败后必须 stop() 复位，否则 isRunning() 一直为 true，
            // 定时重试会被跳过，Redis 恢复后也永远建不起订阅。
            try {
                container.stop();
            } catch (Exception ignored) {
                // 停掉半启动状态即可，不掩盖原始启动失败
            }
            long now = System.currentTimeMillis();
            long last = lastWarnAt.get();
            if (now - last > 60_000L && lastWarnAt.compareAndSet(last, now)) {
                log.warn("Redis WebSocket 广播订阅暂不可用（每 15s 重试，期间发布回退 RabbitMQ）: {}", e.getMessage());
            }
        }
    }

    @PreDestroy
    public void stop() {
        if (container.isRunning()) {
            try {
                container.stop();
            } catch (Exception e) {
                log.debug("停止 Redis WebSocket 广播订阅失败: {}", e.getMessage());
            }
        }
    }
}
