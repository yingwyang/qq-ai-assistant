package com.qqai.component;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;

/** 应用就绪后异步拉起基础 sidecar；事件监听本身保持同步，避免异步代理吞掉监听器注册。 */
@Component
public class ComponentBootStarter {

    private static final Logger log = LoggerFactory.getLogger(ComponentBootStarter.class);

    private final ComponentOrchestrator orchestrator;
    private final ComponentProperties properties;
    private final Executor executor;

    public ComponentBootStarter(ComponentOrchestrator orchestrator, ComponentProperties properties,
                                @Qualifier("messageTaskExecutor") Executor executor) {
        this.orchestrator = orchestrator;
        this.properties = properties;
        this.executor = executor;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void onApplicationReady() {
        executor.execute(this::startBootComponents);
    }

    void startBootComponents() {
        try {
            TimeUnit.MILLISECONDS.sleep(Math.max(0, properties.getBootStartDelayMs()));
            log.info("开始检查开机组件启动状态...");
            orchestrator.startBootComponentsIfNotRunning();
            log.info("开机组件启动检查完成");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            log.warn("开机组件启动检查被中断");
        } catch (Exception e) {
            log.error("开机组件启动检查异常: {}", e.getMessage());
        }
    }
}
