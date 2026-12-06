package com.qqai.service;

import com.qqai.entity.Message;
import com.qqai.repository.MessageRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 补齐历史音视频消息的时长（{@code messages.media_duration}）。
 *
 * <p>新消息在下载/转码回调里就写好了时长；这个任务只负责两类漏网数据：
 * 功能上线前的历史消息，以及下载完成时 ffprobe 恰好失败（文件损坏/占用）的消息。
 * 分批探测、每批独立保存，单条失败不影响整批。</p>
 */
@Component
public class MediaDurationBackfill {

    private static final Logger log = LoggerFactory.getLogger(MediaDurationBackfill.class);

    private static final int DEFAULT_BATCH_SIZE = 200;
    private static final int DEFAULT_MAX_BATCHES = 10;

    /** 需要时长的消息类型：语音、视频、音频；图片不探测 */
    private static final List<Message.MessageType> MEDIA_TYPES = List.of(
            Message.MessageType.VOICE, Message.MessageType.VIDEO, Message.MessageType.AUDIO);

    private final MessageRepository messageRepository;

    private final MediaDurationService mediaDurationService;

    public MediaDurationBackfill(MessageRepository messageRepository, MediaDurationService mediaDurationService) {
        this.messageRepository = messageRepository;
        this.mediaDurationService = mediaDurationService;
    }

    @Value("${media.duration.backfill-batch-size:200}")
    private int batchSize = DEFAULT_BATCH_SIZE;

    @Value("${media.duration.backfill-max-batches:10}")
    private int maxBatches = DEFAULT_MAX_BATCHES;

    /**
     * 启动 45 秒后跑一次，之后每 6 小时一次。
     * 延后启动是为了不和登录同步、FULLTEXT 检查等启动动作抢磁盘。
     */
    @Scheduled(
            initialDelayString = "${media.duration.backfill-initial-delay-ms:45000}",
            fixedDelayString = "${media.duration.backfill-interval-ms:21600000}")
    public void scheduledBackfill() {
        try {
            Map<String, Object> result = backfill();
            if (toInt(result.get("updated")) > 0) {
                log.info("媒体时长补齐完成: {}", result);
            }
        } catch (Exception e) {
            log.warn("媒体时长补齐任务失败: {}", e.toString());
        }
    }

    /**
     * 执行一轮补齐。
     *
     * @return {@code {scanned, updated, failed, remaining}}；remaining 为 true 表示还有下一轮可继续
     */
    public Map<String, Object> backfill() {
        int scanned = 0;
        int updated = 0;
        int failed = 0;
        boolean hasMore = false;
        int size = Math.max(1, batchSize);
        int rounds = Math.max(1, maxBatches);

        for (int i = 0; i < rounds; i++) {
            List<Message> batch = messageRepository.findMediaMessagesWithoutDuration(
                    MEDIA_TYPES, PageRequest.of(0, size));
            if (batch.isEmpty()) {
                hasMore = false;
                break;
            }
            scanned += batch.size();
            hasMore = batch.size() >= size;
            for (Message message : batch) {
                try {
                    Integer seconds = mediaDurationService.probeByContent(message.getContent());
                    if (seconds == null) {
                        failed++;
                        continue;
                    }
                    message.setMediaDuration(seconds);
                    messageRepository.save(message);
                    updated++;
                } catch (Exception e) {
                    failed++;
                    log.debug("补齐消息时长失败: messageId={}, err={}", message.getId(), e.toString());
                }
            }
            if (!hasMore) {
                break;
            }
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("scanned", scanned);
        result.put("updated", updated);
        result.put("failed", failed);
        result.put("remaining", hasMore);
        return result;
    }

    private static int toInt(Object value) {
        return value instanceof Number ? ((Number) value).intValue() : 0;
    }
}
