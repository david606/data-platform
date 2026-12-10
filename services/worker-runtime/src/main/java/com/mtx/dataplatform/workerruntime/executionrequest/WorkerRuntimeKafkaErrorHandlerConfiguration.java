package com.mtx.dataplatform.workerruntime.executionrequest;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.listener.CommonErrorHandler;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.util.backoff.FixedBackOff;

/**
 * Keeps transient execution-request failures retryable instead of allowing the listener container's
 * finite default recovery policy to skip and commit a message. Deterministic contract failures are
 * quarantined and acknowledged by the listener itself; this handler is for failures that escape it.
 *
 * The retry count is intentionally unlimited. The delay is an operational setting, not an event
 * contract decision, and can be tuned per deployment while ADR-0003 remains Proposed.
 */
@Configuration
public class WorkerRuntimeKafkaErrorHandlerConfiguration {
    @Bean
    CommonErrorHandler workerRuntimeCommonErrorHandler(
            @Value("${worker-runtime.kafka.consumer.retry-backoff-ms:1000}") long retryBackoffMs) {
        if (retryBackoffMs < 0) {
            throw new IllegalArgumentException("WORKER_RUNTIME_KAFKA_RETRY_BACKOFF_INVALID");
        }
        var handler = new DefaultErrorHandler(
                new FixedBackOff(retryBackoffMs, FixedBackOff.UNLIMITED_ATTEMPTS));
        handler.setAckAfterHandle(false);
        handler.setCommitRecovered(false);
        return handler;
    }
}
