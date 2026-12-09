package com.mtx.dataplatform.taskcontrol.execution;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.ConcurrentKafkaListenerContainerFactory;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.kafka.listener.CommonErrorHandler;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.util.backoff.FixedBackOff;

/**
 * <pre>
 * Task Execution Kafka 消费配置
 * 用途：配置 Task Control 消费者并确保失败记录不会被自动跳过。
 * 1. 使用手动确认，业务事务提交或 DLT Ledger 确认后才允许确认 Offset。
 * 2. 并发数由配置控制，且必须为正数。
 * 3. Error Handler 不负责业务重试决策，重试与死信状态由持久化账本决定。
 * </pre>
 */
@Configuration
public class TaskExecutionKafkaConsumerConfiguration {

    /**
     * <pre>
     * 创建 Kafka 消费错误处理器。
     * 用途：配置统一消费错误处理器，使异常记录保留在可重试状态，不因容器层有限重试耗尽而跳过源 Offset。
     * 失败时保持记录可重试，不允许因有限重试次数耗尽而跳过源 Offset。
     * </pre>
     */
    @Bean
    CommonErrorHandler taskExecutionKafkaErrorHandler() {
        // 重试账本与 DLT 账本决定记录何时可以推进；失败记录不得被跳过。
        return new DefaultErrorHandler(new FixedBackOff(1_000L, Long.MAX_VALUE));
    }

    /**
     * <pre>
     * 创建手动确认的 Kafka Listener 容器工厂。
     * 用途：创建手动确认的 Listener 容器，绑定 ConsumerFactory 和 Error Handler，并应用正数并发配置。
     * 1. 注入统一 Error Handler 和 ConsumerFactory。
     * 2. 并发数必须为正数，AckMode 固定为 MANUAL。
     * </pre>
     */
    @Bean
    ConcurrentKafkaListenerContainerFactory<String, byte[]> kafkaListenerContainerFactory(
            ConsumerFactory<String, byte[]> consumerFactory,
            CommonErrorHandler taskExecutionKafkaErrorHandler,
            @Value("${task-control.kafka.listener.concurrency:6}") int concurrency) {
        if (concurrency < 1) {
            throw new IllegalArgumentException("Task Control Kafka listener concurrency must be positive");
        }
        ConcurrentKafkaListenerContainerFactory<String, byte[]> factory =
                new ConcurrentKafkaListenerContainerFactory<>();
        factory.setConsumerFactory(consumerFactory);
        factory.setCommonErrorHandler(taskExecutionKafkaErrorHandler);
        factory.setConcurrency(concurrency);
        factory.getContainerProperties().setAckMode(
                org.springframework.kafka.listener.ContainerProperties.AckMode.MANUAL);
        return factory;
    }
}
