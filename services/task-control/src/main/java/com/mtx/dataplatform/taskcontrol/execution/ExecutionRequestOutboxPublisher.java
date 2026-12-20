package com.mtx.dataplatform.taskcontrol.execution;

import com.mtx.dataplatform.contracts.EventPayloadSchemaRegistry;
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
    private static final String EXECUTION_REQUEST_EVENT_TYPE = "task.execution.requested";

    private final ExecutionRequestOutboxStore store;
    private final KafkaTemplate<String, byte[]> kafka;
    private final EventPayloadSchemaRegistry schemaRegistry;
    private final String executionRequestTopic;
    private final boolean enabled;
    private final Duration leaseDuration;
    private final Duration sendTimeout;
    private final int batchSize;

    /**
     * 兼容既有测试与工具装配：使用默认执行请求 Topic。
     *
     * <p>刻意改为静态工厂而不是第二个构造器：Spring 在存在多个构造器且未标注
     * {@code @Autowired} 时会尝试默认构造器并失败。静态工厂既保持调用点可读，
     * 又让容器只看到一个注入构造器。</p>
     */
    public static ExecutionRequestOutboxPublisher withDefaultTopic(
            ExecutionRequestOutboxStore store, KafkaTemplate<String, byte[]> kafka,
            EventPayloadSchemaRegistry schemaRegistry, boolean enabled,
            Duration leaseDuration, Duration sendTimeout, int batchSize) {
        return new ExecutionRequestOutboxPublisher(store, kafka, schemaRegistry,
                TaskExecutionService.DEFAULT_EXECUTION_REQUEST_TOPIC,
                enabled, leaseDuration, sendTimeout, batchSize);
    }

    public ExecutionRequestOutboxPublisher(ExecutionRequestOutboxStore store, KafkaTemplate<String, byte[]> kafka,
            EventPayloadSchemaRegistry schemaRegistry,
            @Value("${task-control.kafka.execution-requested-topic:"
                    + TaskExecutionService.DEFAULT_EXECUTION_REQUEST_TOPIC + "}") String executionRequestTopic,
            @Value("${task-control.outbox.publisher.enabled:true}") boolean enabled,
            @Value("${task-control.outbox.publisher.lease-duration:30s}") Duration leaseDuration,
            @Value("${task-control.outbox.publisher.send-timeout:10s}") Duration sendTimeout,
            @Value("${task-control.outbox.publisher.batch-size:20}") int batchSize) {
        this.store = store;
        this.kafka = kafka;
        this.schemaRegistry = schemaRegistry;
        if (executionRequestTopic == null || executionRequestTopic.isBlank()) {
            throw new IllegalArgumentException("task-control.kafka.execution-requested-topic must not be blank");
        }
        this.executionRequestTopic = executionRequestTopic;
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
                EventPayloadSchemaRegistry.ValidatedEvent event = schemaRegistry.validate(claim.eventPayload());
                String payloadTaskId = event.payload().path("taskId").asText();
                if (!EXECUTION_REQUEST_EVENT_TYPE.equals(event.eventType())
                        || !executionRequestTopic.equals(claim.topic())
                        || !claim.eventId().equals(event.eventId())
                        || !claim.correlationId().equals(event.correlationId())
                        || !claim.kafkaKey().equals(payloadTaskId)
                        || !("task/" + payloadTaskId).equals(event.subject())) {
                    throw new EventPayloadSchemaRegistry.ContractValidationException(
                            "EVENT_OUTBOX_IDENTITY_OR_ROUTE_MISMATCH");
                }

                ProducerRecord<String, byte[]> record = new ProducerRecord<>(claim.topic(), claim.kafkaKey(),
                        claim.eventPayload().getBytes(StandardCharsets.UTF_8));
                add(record, "eventId", event.eventId());
                add(record, "eventType", event.eventType());
                add(record, "schemaVersion", Integer.toString(event.schemaVersion()));
                add(record, "correlationId", event.correlationId());
                add(record, "content-type", "application/json; charset=utf-8");
                var metadata = kafka.send(record).get(sendTimeout.toMillis(), TimeUnit.MILLISECONDS).getRecordMetadata();
                store.markPublished(claim, metadata.partition(), metadata.offset());
            } catch (EventPayloadSchemaRegistry.ContractValidationException exception) {
                // Deterministic contract failures are quarantined, not retried forever.
                store.markQuarantined(claim, exception.errorCode());
            } catch (Exception exception) {
                // Registry I/O and Kafka failures remain retryable; no message is marked published.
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
