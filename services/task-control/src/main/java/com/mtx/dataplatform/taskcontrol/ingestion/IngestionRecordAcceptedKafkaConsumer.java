package com.mtx.dataplatform.taskcontrol.ingestion;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.taskcontrol.execution.KafkaRecordIdentityResolver;
import com.mtx.dataplatform.taskcontrol.execution.TaskExecutionConsumerRetryService;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.support.Acknowledgment;
import org.springframework.stereotype.Component;

import java.time.Duration;

/**
 * Ingestion Record Accepted Kafka 消费适配器。
 * 使用独立消费组和物理记录身份领取 Retry Claim；业务事务提交后才确认 Offset。
 */
@Component
public class IngestionRecordAcceptedKafkaConsumer {

    private static final String TOPIC = "dp.ingestion.record-accepted.v1";
    private static final String CONSUMER_GROUP = "task-control.ingestion-record-accepted";

    private final ObjectMapper objectMapper;
    private final KafkaRecordIdentityResolver identityResolver;
    private final TaskExecutionConsumerRetryService retryService;
    private final IngestionRecordAcceptedService ingestionService;
    private final String leaseOwner;
    private final int maxAttempts;
    private final Duration leaseDuration;

    public IngestionRecordAcceptedKafkaConsumer(
            ObjectMapper objectMapper,
            KafkaRecordIdentityResolver identityResolver,
            TaskExecutionConsumerRetryService retryService,
            IngestionRecordAcceptedService ingestionService,
            @Value("${task-control.kafka.consumer-instance-id:${HOSTNAME:task-control}}") String leaseOwner,
            @Value("${task-control.kafka.retry.max-attempts:5}") int maxAttempts,
            @Value("${task-control.kafka.retry.lease-duration:2m}") Duration leaseDuration) {
        this.objectMapper = objectMapper;
        this.identityResolver = identityResolver;
        this.retryService = retryService;
        this.ingestionService = ingestionService;
        this.leaseOwner = leaseOwner;
        this.maxAttempts = maxAttempts;
        this.leaseDuration = leaseDuration;
        if (maxAttempts < 1 || leaseDuration == null || leaseDuration.isZero() || leaseDuration.isNegative()) {
            throw new IllegalArgumentException("Invalid ingestion Kafka retry configuration");
        }
    }

    @KafkaListener(
            topics = TOPIC,
            groupId = CONSUMER_GROUP,
            concurrency = "${task-control.kafka.ingestion-listener.concurrency:3}",
            containerFactory = "kafkaListenerContainerFactory")
    public void consume(ConsumerRecord<String, byte[]> record, Acknowledgment acknowledgment) {
        String eventId = extractEventId(record.value());
        KafkaRecordIdentityResolver.KafkaPhysicalIdentity physical = identityResolver.resolve(record.topic());
        var identity = new TaskExecutionConsumerRetryService.RecordIdentity(
                CONSUMER_GROUP, physical.clusterId(), physical.topicId(), record.topic(),
                record.partition(), record.offset(), eventId);
        var claim = retryService.claim(identity, leaseOwner, leaseDuration, maxAttempts);

        switch (claim.status()) {
            case "ALREADY_PROCESSED" -> {
                acknowledgment.acknowledge();
                return;
            }
            case "CLAIMED" -> {
                // 业务服务会在 Inbox/Task 事务中再次校验 Claim Token，并原子标记 PROCESSED。
            }
            case "BUSY", "NOT_DUE", "DLT_PENDING" ->
                    throw new IllegalStateException("INGESTION_RECORD_" + claim.status());
            default -> throw new IllegalStateException("UNKNOWN_INGESTION_RETRY_CLAIM_STATUS");
        }

        try {
            ingestionService.processClaimed(record.value(), identity, claim.claimToken());
        } catch (RuntimeException exception) {
            retryService.markRetry(identity, claim.claimToken(), "INGESTION_PROCESSING",
                    safeErrorCode(exception), retryDelay(claim.attemptCount()), maxAttempts);
            throw exception;
        }
        acknowledgment.acknowledge();
    }

    private String extractEventId(byte[] value) {
        if (value == null || value.length == 0) return null;
        try {
            JsonNode root = objectMapper.readTree(value);
            JsonNode id = root == null ? null : root.get("eventId");
            if (id != null && id.isTextual() && !id.asText().isBlank() && id.asText().length() <= 64) {
                return id.asText();
            }
        } catch (Exception ignored) {
            // 非法 JSON 仍按 Kafka 物理身份进入 Retry Ledger，随后由业务校验给出失败结果。
        }
        return null;
    }

    private static String safeErrorCode(Throwable throwable) {
        String message = throwable.getMessage();
        if (message != null && message.matches("[A-Z][A-Z0-9_.-]{0,127}")) return message;
        return throwable instanceof IllegalArgumentException
                ? "INVALID_INGESTION_EVENT" : "INGESTION_PROCESSING_ERROR";
    }

    private static Duration retryDelay(int attempt) {
        long seconds = Math.min(30L, 1L << Math.min(5, Math.max(0, attempt - 1)));
        return Duration.ofSeconds(seconds);
    }
}
