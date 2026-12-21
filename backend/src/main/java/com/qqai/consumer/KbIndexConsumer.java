package com.qqai.consumer;

import com.qqai.config.RabbitMQConfig;
import com.qqai.dto.kb.KbIndexPayload;
import com.qqai.kb.KbIndexService;
import com.qqai.kb.KbVectorSyncService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.stereotype.Component;

/**
 * 群消息向量索引消费者（kb.index.queue）。
 *
 * <p>技术失败抛异常 → RetryTemplate 重试 3 次 → 进 kb.index.dlq；
 * 业务跳过（空消息/已撤回/未启用）直接确认。</p>
 */
@Component
public class KbIndexConsumer {

    private static final Logger log = LoggerFactory.getLogger(KbIndexConsumer.class);

    private final KbIndexService indexService;
    private final KbVectorSyncService vectorSyncService;

    public KbIndexConsumer(KbIndexService indexService, KbVectorSyncService vectorSyncService) {
        this.indexService = indexService;
        this.vectorSyncService = vectorSyncService;
    }

    @RabbitListener(queues = RabbitMQConfig.KB_INDEX_QUEUE, containerFactory = "kbContainerFactory")
    public void consume(KbIndexPayload payload) {
        if (payload == null || payload.getMessageId() == null) {
            log.warn("索引任务载荷非法，丢弃: {}", payload);
            return;
        }
        try {
            String result = indexService.indexMessage(payload.getMessageId());
            vectorSyncService.complete(payload.getMessageId(), result);
            log.debug("索引任务完成 messageId={} result={}", payload.getMessageId(), result);
        } catch (Exception e) {
            vectorSyncService.fail(payload.getMessageId(), e.getMessage());
            throw new RuntimeException("消息向量索引失败 messageId=" + payload.getMessageId(), e);
        }
    }

    @RabbitListener(queues = RabbitMQConfig.KB_INDEX_DLQ, containerFactory = "kbContainerFactory")
    public void consumeDlq(KbIndexPayload payload) {
        log.error("消息向量索引最终失败，已入死信 messageId={}",
                payload == null ? null : payload.getMessageId());
    }
}
