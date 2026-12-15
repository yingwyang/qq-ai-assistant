package com.qqai.service;

import com.qqai.dto.webhook.MediaTaskPayload;
import com.qqai.entity.Message;
import com.qqai.repository.MessageRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 媒体下载任务补偿（自愈）。
 *
 * <p>背景：生产端先把消息以 mediaPending=true 写入数据库，再把任务投递到 RabbitMQ。
 * 如果任务在队列里丢失、被错误消费跳过，或投递时 RabbitMQ 短暂异常，消息会永久停在
 * “图片/视频下载中...”。本服务定期扫描超时未完成的 mediaPending 消息：</p>
 * <ul>
 *   <li>还在合理等待窗口内（created_at 在 maxAge 内）但超过 minAge 仍未完成 → 依据 content 原始 CQ 码重建任务重新入队；</li>
 *   <li>超过 maxAge 或无法解析出媒体段 → 标记失败占位符并清除 mediaPending，避免前端无限转圈。</li>
 * </ul>
 *
 * <p>测试环境必须关闭（{@code app.rabbit.media-recovery-enabled=false}），
 * 避免定时任务在 H2 测试数据上运行并把任务发到真实 RabbitMQ。</p>
 */
@Service
public class MediaPendingRecoveryService {

    private static final Logger log = LoggerFactory.getLogger(MediaPendingRecoveryService.class);

    private final MessageRepository messageRepository;
    private final MessageQueueService messageQueueService;
    private final MessageBroadcastService messageBroadcastService;
    private final MediaDownloadService mediaDownloadService;
    private final boolean enabled;
    private final long minAgeSeconds;
    private final long maxAgeHours;
    private final int batchSize;
    private final int maxBatches;

    public MediaPendingRecoveryService(
            MessageRepository messageRepository,
            MessageQueueService messageQueueService,
            MessageBroadcastService messageBroadcastService,
            MediaDownloadService mediaDownloadService,
            @Value("${app.rabbit.media-recovery-enabled:true}") boolean enabled,
            @Value("${app.rabbit.media-recovery-min-age-seconds:900}") long minAgeSeconds,
            @Value("${app.rabbit.media-recovery-max-age-hours:6}") long maxAgeHours,
            @Value("${app.rabbit.media-recovery-batch-size:200}") int batchSize,
            @Value("${app.rabbit.media-recovery-max-batches:3}") int maxBatches) {
        this.messageRepository = messageRepository;
        this.messageQueueService = messageQueueService;
        this.messageBroadcastService = messageBroadcastService;
        this.mediaDownloadService = mediaDownloadService;
        this.enabled = enabled;
        this.minAgeSeconds = Math.max(1, minAgeSeconds);
        this.maxAgeHours = Math.max(1, maxAgeHours);
        this.batchSize = Math.max(1, Math.min(batchSize, 1000));
        this.maxBatches = Math.max(1, Math.min(maxBatches, 20));
    }

    @Scheduled(
            initialDelayString = "${app.rabbit.media-recovery-initial-delay-ms:30000}",
            fixedDelayString = "${app.rabbit.media-recovery-interval-ms:60000}")
    public void scheduledRecovery() {
        if (!enabled) {
            return;
        }
        try {
            Map<String, Object> result = recoverStuck();
            if (toInt(result.get("requeued")) > 0 || toInt(result.get("expired")) > 0
                    || toInt(result.get("failed")) > 0) {
                log.info("媒体待下载补偿完成: {}", result);
            }
        } catch (Exception e) {
            log.warn("媒体待下载补偿任务失败: {}", e.toString());
        }
    }

    /**
     * 扫描并处理一批超时未完成的媒体任务。
     *
     * @return {scanned, requeued, expired, failed, remaining}
     */
    public Map<String, Object> recoverStuck() {
        LocalDateTime now = LocalDateTime.now();
        LocalDateTime cutoff = now.minusSeconds(minAgeSeconds);
        LocalDateTime expireBefore = now.minusHours(maxAgeHours);

        int scanned = 0;
        int requeued = 0;
        int expired = 0;
        int failed = 0;

        for (int round = 0; round < maxBatches; round++) {
            List<Message> batch = messageRepository.findPendingMediaBefore(cutoff, PageRequest.of(0, batchSize));
            if (batch == null || batch.isEmpty()) {
                break;
            }
            scanned += batch.size();
            for (Message message : batch) {
                if (message == null) {
                    continue;
                }
                if (message.getCreatedAt() == null || message.getCreatedAt().isBefore(expireBefore)) {
                    if (markExpired(message, resolveFailurePlaceholder(message.getContent()))) {
                        expired++;
                    }
                    continue;
                }
                MediaTaskPayload payload = buildPayload(message);
                if (payload == null) {
                    if (markExpired(message, resolveFailurePlaceholder(message.getContent()))) {
                        expired++;
                    }
                    continue;
                }
                try {
                    messageQueueService.sendMediaDownload(payload);
                    requeued++;
                    log.info("补偿重新入队媒体任务: messageId={}, mediaType={}", message.getId(), payload.getMediaType());
                } catch (Exception e) {
                    failed++;
                    log.warn("补偿媒体任务入队失败（下轮重试）: messageId={}, err={}", message.getId(), e.toString());
                }
            }
            if (batch.size() < batchSize) {
                break;
            }
        }

        List<Message> remain = messageRepository.findPendingMediaBefore(cutoff, PageRequest.of(0, 1));
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("scanned", scanned);
        result.put("requeued", requeued);
        result.put("expired", expired);
        result.put("failed", failed);
        result.put("remaining", remain != null && !remain.isEmpty());
        return result;
    }

    private MediaTaskPayload buildPayload(Message message) {
        String content = message.getContent();
        if (content == null || content.isBlank() || message.getGroupId() == null) {
            return null;
        }
        String mediaType;
        String defaultExt;
        if (content.contains("[CQ:image")) {
            mediaType = "images";
            defaultExt = ".jpg";
        } else if (content.contains("[CQ:video")) {
            mediaType = "video";
            defaultExt = ".mp4";
        } else {
            return null;
        }
        String url = safeExtractUrl(content);
        String fileId = safeExtractFileId(content);
        if ((url == null || url.isBlank()) && (fileId == null || fileId.isBlank())) {
            return null;
        }
        MediaTaskPayload payload = new MediaTaskPayload(
                content, url, message.getGroupId(), mediaType, resolveExtension(fileId, url, defaultExt), fileId);
        payload.setMessageId(message.getId());
        // 与 MessageParserService 的 addMediaTask 保持一致：消息已入库，CQ 段来自消息内容
        payload.setTrustedSource(true);
        return payload;
    }

    private String safeExtractUrl(String content) {
        try {
            return mediaDownloadService.extractUrlFromCQ(content);
        } catch (Exception e) {
            log.debug("补偿解析媒体 url 失败: messageId 关联内容无需输出, err={}", e.toString());
            return null;
        }
    }

    private String safeExtractFileId(String content) {
        try {
            return mediaDownloadService.extractFileFromCQ(content);
        } catch (Exception e) {
            log.debug("补偿解析媒体 fileId 失败: err={}", e.toString());
            return null;
        }
    }

    private static String resolveExtension(String fileId, String url, String defaultExt) {
        String candidate = (fileId != null && !fileId.isBlank()) ? fileId : url;
        if (candidate != null) {
            int query = candidate.indexOf('?');
            if (query >= 0) {
                candidate = candidate.substring(0, query);
            }
            int slash = Math.max(candidate.lastIndexOf('/'), candidate.lastIndexOf('\\'));
            int dot = candidate.lastIndexOf('.');
            if (dot > slash && candidate.length() - dot <= 6) {
                String ext = candidate.substring(dot);
                if (ext.matches("\\.[A-Za-z0-9]{1,5}")) {
                    return ext.toLowerCase();
                }
            }
        }
        return defaultExt;
    }

    private boolean markExpired(Message message, String placeholder) {
        try {
            message.setMediaPending(false);
            message.setContent(placeholder);
            Message saved = messageRepository.save(message);
            try {
                messageBroadcastService.broadcastMessageUpdate(saved != null ? saved : message);
            } catch (Exception e) {
                log.debug("补偿失败占位广播异常（可忽略）: messageId={}, err={}", message.getId(), e.toString());
            }
            return true;
        } catch (Exception e) {
            log.warn("标记媒体下载失败占位异常: messageId={}, err={}", message.getId(), e.toString());
            return false;
        }
    }

    private static String resolveFailurePlaceholder(String content) {
        if (content != null && content.contains("[CQ:video")) {
            return "[视频已过期]";
        }
        if (content != null && content.contains("[CQ:image")) {
            return "[图片已过期]";
        }
        return "[媒体已过期]";
    }

    private static int toInt(Object value) {
        return value instanceof Number ? ((Number) value).intValue() : 0;
    }
}
