package com.qqai.kb;

import com.qqai.entity.KbVectorSyncTask;
import com.qqai.repository.KbVectorSyncRepository;
import com.qqai.repository.MessageEmbeddingRepository;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/** Qdrant 与 MySQL 的轻量容量对账、Outbox 积压和 Prometheus 指标。 */
@Service
public class KbQdrantOpsService {

    private static final Logger log = LoggerFactory.getLogger(KbQdrantOpsService.class);
    private static final EnumSet<KbVectorSyncTask.Status> BACKLOG = EnumSet.of(
            KbVectorSyncTask.Status.PENDING,
            KbVectorSyncTask.Status.DELETE_PENDING,
            KbVectorSyncTask.Status.PROCESSING,
            KbVectorSyncTask.Status.FAILED);

    private final MessageEmbeddingRepository embeddingRepository;
    private final KbVectorSyncRepository syncRepository;
    private final QdrantKbVectorStore qdrantVectorStore;
    private final KbProperties properties;

    private final AtomicLong mysqlCount = new AtomicLong(-1);
    private final AtomicLong qdrantCount = new AtomicLong(-1);
    private final AtomicLong drift = new AtomicLong();
    private final AtomicLong backlog = new AtomicLong();
    private final AtomicLong failed = new AtomicLong();
    private final AtomicLong reconcileOk = new AtomicLong();

    private volatile Instant lastCheckAt;
    private volatile String lastError;

    public KbQdrantOpsService(MessageEmbeddingRepository embeddingRepository,
                              KbVectorSyncRepository syncRepository,
                              QdrantKbVectorStore qdrantVectorStore,
                              KbProperties properties,
                              MeterRegistry meterRegistry) {
        this.embeddingRepository = embeddingRepository;
        this.syncRepository = syncRepository;
        this.qdrantVectorStore = qdrantVectorStore;
        this.properties = properties;
        registerGauge(meterRegistry, "qqai.kb.vector.mysql.count", mysqlCount);
        registerGauge(meterRegistry, "qqai.kb.vector.qdrant.count", qdrantCount);
        registerGauge(meterRegistry, "qqai.kb.vector.count.drift", drift);
        registerGauge(meterRegistry, "qqai.kb.vector.sync.backlog", backlog);
        registerGauge(meterRegistry, "qqai.kb.vector.sync.failed", failed);
        registerGauge(meterRegistry, "qqai.kb.vector.reconcile.ok", reconcileOk);
    }

    @Scheduled(fixedDelayString = "${kb.qdrant.reconcile-interval-ms:300000}", initialDelayString = "30000")
    public void scheduledReconcile() {
        try {
            runReconcile();
        } catch (Exception e) {
            log.error("Qdrant 容量对账失败: {}", e.getMessage(), e);
        }
    }

    public synchronized Map<String, Object> runReconcile() {
        Instant now = Instant.now();
        lastCheckAt = now;
        if (!properties.getQdrant().isEnabled()) {
            lastError = null;
            reconcileOk.set(0);
            return status();
        }
        try {
            if (!qdrantVectorStore.available()) {
                throw new IllegalStateException("Qdrant enabled but unavailable");
            }
            long mysql = embeddingRepository.countByModelAndDim(
                    properties.getEmbedding().getModel(), properties.getEmbedding().getDim());
            long qdrant = qdrantVectorStore.pointCount();
            long pending = syncRepository.countByStatusIn(BACKLOG);
            long failures = syncRepository.countByStatusIn(EnumSet.of(KbVectorSyncTask.Status.FAILED));
            long delta = qdrant - mysql;
            boolean accepted = Math.abs(delta) <= Math.max(0, properties.getQdrant().getDriftWarnThreshold());

            mysqlCount.set(mysql);
            qdrantCount.set(qdrant);
            drift.set(delta);
            backlog.set(pending);
            failed.set(failures);
            reconcileOk.set(accepted ? 1 : 0);
            lastError = accepted ? null : "count drift exceeds threshold";
            if (!accepted) {
                log.warn("Qdrant 容量漂移超阈值: mysql={} qdrant={} drift={} pending={} failed={}",
                        mysql, qdrant, delta, pending, failures);
            }
        } catch (Exception e) {
            reconcileOk.set(0);
            lastError = e.getMessage();
            throw e;
        }
        return status();
    }

    public Map<String, Object> status() {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("enabled", properties.getQdrant().isEnabled());
        data.put("mysqlCount", mysqlCount.get());
        data.put("qdrantCount", qdrantCount.get());
        data.put("drift", drift.get());
        data.put("driftWarnThreshold", properties.getQdrant().getDriftWarnThreshold());
        data.put("syncBacklog", backlog.get());
        data.put("syncFailed", failed.get());
        data.put("lastCheckAt", lastCheckAt == null ? null : lastCheckAt.toString());
        data.put("lastError", lastError);
        data.put("healthy", properties.getQdrant().isEnabled() ? reconcileOk.get() == 1 : null);
        return data;
    }

    private static void registerGauge(MeterRegistry registry, String name, AtomicLong value) {
        Gauge.builder(name, value, AtomicLong::get).register(registry);
    }
}
