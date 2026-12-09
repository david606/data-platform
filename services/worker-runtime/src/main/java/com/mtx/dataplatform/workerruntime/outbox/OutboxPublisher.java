package com.mtx.dataplatform.workerruntime.outbox;

import org.apache.kafka.clients.producer.RecordMetadata;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/**
 * Publishes durable outbox records. A broker acknowledgement precedes SENT;
 * a crash after broker acknowledgement may cause a duplicate, which consumers deduplicate by eventId.
 */
@Component
public class OutboxPublisher {
    private static final String SUCCEEDED_TOPIC = "dp.task.execution-succeeded.v1";
    private static final String FAILED_TOPIC = "dp.task.execution-failed.v1";

    private final OutboxStore store;
    private final KafkaTemplate<String, byte[]> kafka;
    private final boolean enabled;
    private final Duration leaseDuration;
    private final Duration sendTimeout;
    private final int batchSize;

    public OutboxPublisher(OutboxStore store, KafkaTemplate<String, byte[]> kafka,
            @Value("${worker-runtime.outbox.publisher.enabled:true}") boolean enabled,
            @Value("${worker-runtime.outbox.publisher.lease-duration:30s}") Duration leaseDuration,
            @Value("${worker-runtime.outbox.publisher.send-timeout:10s}") Duration sendTimeout,
            @Value("${worker-runtime.outbox.publisher.batch-size:20}") int batchSize) {
        this.store = store;
        this.kafka = kafka;
        this.enabled = enabled;
        this.leaseDuration = leaseDuration;
        this.sendTimeout = sendTimeout;
        this.batchSize = batchSize;
    }

    @Scheduled(fixedDelayString = "${worker-runtime.outbox.publisher.poll-delay:1000}")
    public void publishPending() {
        if (!enabled) return;
        for (int i = 0; i < batchSize; i++) {
            OutboxStore.Claim claim = store.claimNext(leaseDuration);
            if (claim == null) return;
            try {
                String topic = switch (claim.eventType()) {
                    case "task.execution.succeeded" -> SUCCEEDED_TOPIC;
                    case "task.execution.failed" -> FAILED_TOPIC;
                    default -> throw new IllegalArgumentException("UNSUPPORTED_OUTBOX_EVENT_TYPE");
                };
                RecordMetadata metadata = kafka.send(topic, claim.taskId(),
                        claim.eventPayload().getBytes(StandardCharsets.UTF_8))
                        .get(sendTimeout.toMillis(), TimeUnit.MILLISECONDS).getRecordMetadata();
                store.markSent(claim, metadata.partition(), metadata.offset());
            } catch (Exception exception) {
                store.markRetry(claim, safeErrorCode(exception));
            }
        }
    }

    private static String safeErrorCode(Exception exception) {
        Throwable cause = exception;
        while (cause.getCause() != null) cause = cause.getCause();
        String name = cause.getClass().getSimpleName().toUpperCase();
        return name.matches("[A-Z][A-Z0-9_]{0,127}") ? name : "KAFKA_PUBLISH_FAILED";
    }
}
