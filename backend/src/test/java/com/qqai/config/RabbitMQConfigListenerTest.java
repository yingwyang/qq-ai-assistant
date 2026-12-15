package com.qqai.config;

import org.junit.jupiter.api.Test;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.amqp.rabbit.listener.SimpleMessageListenerContainer;
import org.springframework.amqp.rabbit.config.SimpleRabbitListenerContainerFactory;
import org.springframework.test.util.ReflectionTestUtils;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

/**
 * 防止测试环境重新启动 RabbitMQ 监听器抢占运行中后端的真实消息；
 * 同时锁定媒体下载并发与 prefetch 配置。
 */
class RabbitMQConfigListenerTest {

    private SimpleMessageListenerContainer buildContainer(boolean autoStartup) {
        RabbitMQConfig config = new RabbitMQConfig();
        ReflectionTestUtils.setField(config, "listenersAutoStartup", autoStartup);
        ReflectionTestUtils.setField(config, "mediaConcurrency", 4);
        ReflectionTestUtils.setField(config, "mediaPrefetch", 2);
        SimpleRabbitListenerContainerFactory factory = config.mediaContainerFactory(mock(ConnectionFactory.class));
        SimpleRabbitListenerEndpointShim endpoint = new SimpleRabbitListenerEndpointShim();
        return factory.createListenerContainer(endpoint);
    }

    @Test
    void testProfileDisablesListenerAutoStartup() {
        SimpleMessageListenerContainer container = buildContainer(false);
        assertFalse(container.isAutoStartup(), "测试上下文不得自动启动监听器消费共享 RabbitMQ");
    }

    @Test
    void productionListenerStartsWithFourConcurrentConsumersAndPrefetchTwo() {
        SimpleMessageListenerContainer container = buildContainer(true);
        assertTrue(container.isAutoStartup());
        assertEquals(4, ReflectionTestUtils.getField(container, "concurrentConsumers"));
        assertEquals(4, ReflectionTestUtils.getField(container, "maxConcurrentConsumers"));
        assertEquals(2, ReflectionTestUtils.getField(container, "prefetchCount"));
    }

    /** 避免依赖具体 endpoint 内部字段，只提供 createListenerContainer 所需标识。 */
    private static class SimpleRabbitListenerEndpointShim
            extends org.springframework.amqp.rabbit.config.SimpleRabbitListenerEndpoint {
        SimpleRabbitListenerEndpointShim() {
            setId("test-media-listener");
            setQueueNames("media.download.queue");
            setMessageListener(message -> { });
        }
    }
}
