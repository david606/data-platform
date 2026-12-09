package com.mtx.dataplatform.taskcontrol.execution;

import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.springframework.boot.autoconfigure.kafka.KafkaProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.ConcurrentKafkaListenerContainerFactory;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.kafka.listener.CommonErrorHandler;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.util.backoff.FixedBackOff;

/** Explicitly disables auto-commit and prevents failed records from being skipped. */
@Configuration
public class TaskExecutionKafkaConsumerConfiguration {

    @Bean
    CommonErrorHandler taskExecutionKafkaErrorHandler() {
        // The database retry ledger controls eligibility and the maximum business attempts.
        // Keep the source offset blocked until processing succeeds or a later DLT adapter confirms forwarding.
        return new DefaultErrorHandler(new FixedBackOff(1_000L, Long.MAX_VALUE));
    }

    @Bean
    ConcurrentKafkaListenerContainerFactory<String, byte[]> kafkaListenerContainerFactory(
            ConsumerFactory<String, byte[]> consumerFactory,
            CommonErrorHandler taskExecutionKafkaErrorHandler) {
        ConcurrentKafkaListenerContainerFactory<String, byte[]> factory =
                new ConcurrentKafkaListenerContainerFactory<>();
        factory.setConsumerFactory(consumerFactory);
        factory.setCommonErrorHandler(taskExecutionKafkaErrorHandler);
        factory.getContainerProperties().setAckMode(
                org.springframework.kafka.listener.ContainerProperties.AckMode.MANUAL);
        return factory;
    }
}
