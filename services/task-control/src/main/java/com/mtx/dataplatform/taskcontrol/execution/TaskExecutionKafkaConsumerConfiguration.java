package com.mtx.dataplatform.taskcontrol.execution;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.ConcurrentKafkaListenerContainerFactory;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.kafka.listener.CommonErrorHandler;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.util.backoff.FixedBackOff;

/** Keeps failed source records retryable and isolates the current six-partition local topology. */
@Configuration
public class TaskExecutionKafkaConsumerConfiguration {

    @Bean
    CommonErrorHandler taskExecutionKafkaErrorHandler() {
        // The durable retry/DLT ledgers decide when a record may advance; never skip a failed offset.
        return new DefaultErrorHandler(new FixedBackOff(1_000L, Long.MAX_VALUE));
    }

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
