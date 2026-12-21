package com.qqai.kb;

import com.qqai.dto.kb.KbIndexPayload;
import com.qqai.entity.KbVectorSyncTask;
import com.qqai.repository.KbVectorSyncRepository;
import com.qqai.service.MessageQueueService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.EnumSet;
import java.util.List;
import java.util.Objects;

/**
 * 持久化向量同步任务的中继器。
 *
 * <p>消息事务只负责写入/更新任务，实际 MQ 投递由本服务轮询完成。投递失败、
 * 消费失败和进程中断都保留任务状态，后续按退避时间重试。</p>
 */
@Service
public class KbVectorSyncService {

    private static final Logger log = LoggerFactory.getLogger(KbVectorSyncService.class);
    private static final EnumSet<KbVectorSyncTask.Status> DUE_STATUSES = EnumSet.of(
            KbVectorSyncTask.Status.PENDING,
            KbVectorSyncTask.Status.DELETE_PENDING,
            KbVectorSyncTask.Status.FAILED);

    private final KbVectorSyncRepository repository;
    private final KbProperties properties;
    private final MessageQueueService messageQueueService;

    public KbVectorSyncService(KbVectorSyncRepository repository,
                               KbProperties properties,
                               MessageQueueService messageQueueService) {
        this.repository = repository;
        this.properties = properties;
        this.messageQueueService = messageQueueService;
    }

    /** 在消息事务内登记 upsert；知识库关闭时不创建新任务。 */
    public int enqueueUpsert(Long messageId) {
        if (!canEnqueue() || messageId == null || !properties.isEnabled()) return 0;
        repository.enqueue(messageId, KbVectorSyncTask.Operation.UPSERT.name(),
                KbVectorSyncTask.Status.PENDING.name(), properties.getEmbedding().getModel(),
                null, LocalDateTime.now());
        return 1;
    }

    public int enqueueUpserts(Collection<Long> messageIds) {
        if (!canEnqueue() || messageIds == null || messageIds.isEmpty() || !properties.isEnabled()) return 0;
        int queued = 0;
        for (Long id : messageIds.stream().filter(Objects::nonNull).distinct().toList()) {
            queued += enqueueUpsert(id) > 0 ? 1 : 0;
        }
        return queued;
    }

    /** 删除事件即使知识库暂时关闭也要落库，避免旧向量失去下架机会。 */
    public int enqueueDelete(Long messageId) {
        if (!syncEnabled() || messageId == null) return 0;
        repository.enqueue(messageId, KbVectorSyncTask.Operation.DELETE.name(),
                KbVectorSyncTask.Status.DELETE_PENDING.name(), properties.getEmbedding().getModel(),
                null, LocalDateTime.now());
        return 1;
    }

    public int enqueueDeletes(Collection<Long> messageIds) {
        if (!syncEnabled() || messageIds == null || messageIds.isEmpty()) return 0;
        int queued = 0;
        for (Long id : messageIds.stream().filter(Objects::nonNull).distinct().toList()) {
            queued += enqueueDelete(id) > 0 ? 1 : 0;
        }
        return queued;
    }

    @Scheduled(fixedDelayString = "${kb.sync.relay-interval-ms:5000}", initialDelayString = "10000")
    public synchronized void scheduledRelay() {
        try {
            int sent = relayDueTasks();
            if (sent > 0) {
                log.info("向量同步任务已投递 {} 条", sent);
            }
        } catch (Exception e) {
            log.error("向量同步任务中继失败，等待下一轮: {}", e.getMessage(), e);
        }
    }

    /** 将到期任务先 claim 再投递；MQ 发送失败时立即回写 FAILED。 */
    public synchronized int relayDueTasks() {
        if (!syncEnabled()) return 0;
        LocalDateTime now = LocalDateTime.now();
        int timeout = Math.max(10, properties.getSync().getProcessingTimeoutSeconds());
        repository.recoverStaleProcessing(now.minusSeconds(timeout), now);

        List<KbVectorSyncTask> tasks = repository
                .findTop100ByStatusInAndNextRetryAtLessThanEqualOrderByIdAsc(DUE_STATUSES, now);
        int sent = 0;
        for (KbVectorSyncTask task : tasks) {
            if (task.getOperation() == KbVectorSyncTask.Operation.UPSERT && !properties.isEnabled()) {
                continue;
            }
            int claimed = repository.claim(task.getId(),
                    EnumSet.of(task.getStatus()), KbVectorSyncTask.Status.PROCESSING, now);
            if (claimed == 0) continue;
            try {
                messageQueueService.sendKbIndex(new KbIndexPayload(task.getMessageId()));
                sent++;
            } catch (Exception e) {
                fail(task.getMessageId(), e.getMessage());
            }
        }
        return sent;
    }

    /** 消费者成功后收敛任务状态；DELETE 任务即使源消息已不存在也视为完成。 */
    public void complete(Long messageId, String result) {
        if (messageId == null) return;
        KbVectorSyncTask task = repository.findByMessageId(messageId).orElse(null);
        if (task == null) return;
        if (task.getOperation() == KbVectorSyncTask.Operation.UPSERT && !properties.isEnabled()) {
            return;
        }
        KbVectorSyncTask.Status status = task.getOperation() == KbVectorSyncTask.Operation.DELETE
                ? KbVectorSyncTask.Status.DELETED
                : KbVectorSyncTask.Status.INDEXED;
        repository.markCompleted(messageId, status, LocalDateTime.now());
        log.debug("向量同步任务完成 messageId={} result={} status={}", messageId, result, status);
    }

    public void fail(Long messageId, String error) {
        if (messageId == null) return;
        KbVectorSyncTask task = repository.findByMessageId(messageId).orElse(null);
        if (task == null) return;
        int nextAttempt = task.getAttempts() + 1;
        long seconds = Math.min(Math.max(5, properties.getSync().getMaxBackoffSeconds()),
                5L * (1L << Math.min(nextAttempt, 6)));
        LocalDateTime now = LocalDateTime.now();
        repository.markFailed(messageId, KbVectorSyncTask.Status.FAILED,
                now.plusSeconds(seconds), truncate(error), now);
        log.warn("向量同步任务失败 messageId={} attempt={} retryIn={}s err={}",
                messageId, nextAttempt, seconds, error);
    }

    public long pendingCount() {
        return repository.countByStatusIn(DUE_STATUSES);
    }

    private boolean canEnqueue() {
        return syncEnabled();
    }

    private boolean syncEnabled() {
        return properties.getSync().isEnabled();
    }

    private static String truncate(String error) {
        if (error == null) return null;
        return error.length() <= 1000 ? error : error.substring(0, 1000);
    }
}
