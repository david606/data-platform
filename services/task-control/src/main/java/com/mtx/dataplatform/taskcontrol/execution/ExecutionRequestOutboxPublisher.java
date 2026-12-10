package com.mtx.dataplatform.taskcontrol.execution;

import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.header.internals.RecordHeader;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.TimeUnit;

/**
 * Publishes committed execution requests. Broker acknowledgement is required before marking PUBLISHED;
 * an uncertain acknowledgement is retried with the original eventId for consumer-side idempotency.
 */
@Component
public class ExecutionRequestOutboxPublisher {
    private final ExecutionRequestOutboxStore store;
    private final KafkaTemplate<String, byte[]> kafka;
    private final boolean enabled;
    private final Duration leaseDuration;
    private final Duration sendTimeout;
    private final int batchSize;

    public ExecutionRequestOutboxPublisher(ExecutionRequestOutboxStore store, KafkaTemplate<String, byte[]> kafka,
            @Value("${task-control.outbox.publisher.enabled:true}") boolean enabled,
            @Value("${task-control.outbox.publisher.lease-duration:30s}") Duration leaseDuration,
            @Value("${task-control.outbox.publisher.send-timeout:10s}") Duration sendTimeout,
            @Value("${task-control.outbox.publisher.batch-size:20}") int batchSize) {
        this.store = store;
        this.kafka = kafka;
        this.enabled = enabled;
        this.leaseDuration = leaseDuration;
        this.sendTimeout = sendTimeout;
        this.batchSize = batchSize;
        if (batchSize < 1) throw new IllegalArgumentException("Outbox batch size must be positive");
    }

    @Scheduled(fixedDelayString = "${task-control.outbox.publisher.poll-delay:1000}")
    public void publishPending() {
        if (!enabled) return;
        for (int i = 0; i < batchSize; i++) {
            ExecutionRequestOutboxStore.Claim claim = store.claimNext(leaseDuration);
            if (claim == null) return;
            try {
                ProducerRecord<String, byte[]> record = new ProducerRecord<>(claim.topic(), claim.kafkaKey(),
                        claim.eventPayload().getBytes(StandardCharsets.UTF_8));
                add(record, "eventId", claim.eventId());
                add(record, "eventType", "task.execution.requested");
                add(record, "schemaVersion", "1");
                add(record, "correlationId", claim.correlationId());
                add(record, "content-type", "application/json; charset=utf-8");
                var metadata = kafka.send(record).get(sendTimeout.toMillis(), TimeUnit.MILLISECONDS).getRecordMetadata();
                store.markPublished(claim, metadata.partition(), metadata.offset());
            } catch (Exception exception) {
                store.markRetry(claim, safeErrorCode(exception));
            }
        }
    }

    private static void add(ProducerRecord<String, byte[]> record, String name, String value) {
        record.headers().add(new RecordHeader(name, value.getBytes(StandardCharsets.UTF_8)));
    }

    private static String safeErrorCode(Exception exception) {
        Throwable cause = exception;
        while (cause.getCause() != null) cause = cause.getCause();
        String name = cause.getClass().getSimpleName().toUpperCase();
        return name.matches("[A-Z][A-Z0-9_]{0,127}") ? name : "KAFKA_PUBLISH_FAILED";
    }
}
