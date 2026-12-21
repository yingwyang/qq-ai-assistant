package com.qqai.kb;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;

import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;

/** 后端启动后等待 embedding sidecar 就绪并完成模型首次加载，避免 Outbox 首轮请求撞上冷启动超时。 */
@Service
public class KbEmbeddingWarmupService {

    private static final Logger log = LoggerFactory.getLogger(KbEmbeddingWarmupService.class);
    private static final long RETRY_MILLIS = 3000L;

    private final KbProperties properties;
    private final KbEmbeddingClient embeddingClient;
    private final Executor executor;

    public KbEmbeddingWarmupService(KbProperties properties, KbEmbeddingClient embeddingClient,
                                    @Qualifier("messageTaskExecutor") Executor executor) {
        this.properties = properties;
        this.embeddingClient = embeddingClient;
        this.executor = executor;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void onApplicationReady() {
        executor.execute(this::warmupOnStartup);
    }

    public void warmupOnStartup() {
        if (!properties.isEnabled() || !properties.getEmbedding().isWarmupOnStart()) {
            return;
        }
        long deadline = System.currentTimeMillis() + Math.max(5000, properties.getEmbedding().getWarmupTimeoutMs());
        int attempt = 0;
        Exception last = null;
        while (System.currentTimeMillis() < deadline) {
            attempt++;
            try {
                embeddingClient.warmup();
                log.info("Embedding sidecar 预热完成 attempt={}", attempt);
                return;
            } catch (Exception e) {
                last = e;
                log.info("Embedding sidecar 尚未就绪 attempt={}: {}", attempt, e.getMessage());
            }
            try {
                TimeUnit.MILLISECONDS.sleep(RETRY_MILLIS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
        log.warn("Embedding sidecar 预热超时 attempts={} lastError={}", attempt,
                last == null ? null : last.getMessage());
    }
}
