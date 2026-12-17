package com.mtx.dataplatform.taskcontrol.ingestion;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.taskcontrol.execution.KafkaRecordIdentityResolver;
import com.mtx.dataplatform.taskcontrol.execution.TaskExecutionConsumerRetryService;
import com.mtx.dataplatform.taskcontrol.execution.TaskExecutionDeadLetterService;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.support.Acknowledgment;
import org.springframework.stereotype.Component;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Duration;

/**
 * Ingestion Record Accepted Kafka 消费适配器。
 * 使用独立消费组和物理记录身份领取 Retry Claim；业务事务提交后才确认 Offset。
 */
@Component
public class IngestionRecordAcceptedKafkaConsumer {

    private static final Logger log = LoggerFactory.getLogger(IngestionRecordAcceptedKafkaConsumer.class);

    private static final String DEFAULT_TOPIC = "dp.ingestion.record-accepted.v1";
    private static final String DEFAULT_CONSUMER_GROUP = "task-control.ingestion-record-accepted";

    private final ObjectMapper objectMapper;
    private final KafkaRecordIdentityResolver identityResolver;
    private final TaskExecutionConsumerRetryService retryService;
    private final IngestionRecordAcceptedService ingestionService;
    private final TaskExecutionDeadLetterService deadLetterService;
    private final String deadLetterTopic;
    private final String leaseOwner;
    private final int maxAttempts;
    private final Duration leaseDuration;

    /*
     * Field defaults keep directly constructed unit-test adapters aligned with production defaults.
     * Spring overrides these values so isolated broker tests can use a dedicated topic/group.
     */
    @Value("${task-control.kafka.ingestion-listener.topic:dp.ingestion.record-accepted.v1}")
    private String topic = DEFAULT_TOPIC;

    @Value("${task-control.kafka.ingestion-listener.group-id:task-control.ingestion-record-accepted}")
    private String consumerGroup = DEFAULT_CONSUMER_GROUP;

    public IngestionRecordAcceptedKafkaConsumer(
            ObjectMapper objectMapper,
            KafkaRecordIdentityResolver identityResolver,
            TaskExecutionConsumerRetryService retryService,
            IngestionRecordAcceptedService ingestionService,
            TaskExecutionDeadLetterService deadLetterService,
            @Value("${task-control.kafka.ingestion-dlt.topic:dp.ingestion.record-accepted-dead-letter.v1}") String deadLetterTopic,
            @Value("${task-control.kafka.consumer-instance-id:${HOSTNAME:task-control}}") String leaseOwner,
            @Value("${task-control.kafka.retry.max-attempts:5}") int maxAttempts,
            @Value("${task-control.kafka.retry.lease-duration:2m}") Duration leaseDuration) {
        this.objectMapper = objectMapper;
        this.identityResolver = identityResolver;
        this.retryService = retryService;
        this.ingestionService = ingestionService;
        this.deadLetterService = deadLetterService;
        this.deadLetterTopic = deadLetterTopic;
        this.leaseOwner = leaseOwner;
        this.maxAttempts = maxAttempts;
        this.leaseDuration = leaseDuration;
        if (maxAttempts < 1 || leaseDuration == null || leaseDuration.isZero() || leaseDuration.isNegative()
                || deadLetterTopic == null || deadLetterTopic.isBlank()) {
            throw new IllegalArgumentException("Invalid ingestion Kafka retry configuration");
        }
    }

    @KafkaListener(
            topics = "${task-control.kafka.ingestion-listener.topic:dp.ingestion.record-accepted.v1}",
            groupId = "${task-control.kafka.ingestion-listener.group-id:task-control.ingestion-record-accepted}",
            concurrency = "${task-control.kafka.ingestion-listener.concurrency:3}",
            autoStartup = "${task-control.kafka.ingestion-listener.auto-startup:true}",
            containerFactory = "kafkaListenerContainerFactory")
    public void consume(ConsumerRecord<String, byte[]> record, Acknowledgment acknowledgment) {
        String eventId = extractEventId(record.value());
        KafkaRecordIdentityResolver.KafkaPhysicalIdentity physical = identityResolver.resolve(record.topic());
        var identity = new TaskExecutionConsumerRetryService.RecordIdentity(
                consumerGroup, physical.clusterId(), physical.topicId(), record.topic(),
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
            case "DLT_PENDING" -> {
                forwardToDeadLetter(record, identity, "INGESTION_PROCESSING", "RETRY_EXHAUSTED");
                acknowledgment.acknowledge();
                return;
            }
            case "BUSY", "NOT_DUE" ->
                    throw new IllegalStateException("INGESTION_RECORD_" + claim.status());
            default -> throw new IllegalStateException("UNKNOWN_INGESTION_RETRY_CLAIM_STATUS");
        }

        try {
            ingestionService.processClaimed(record.value(), identity, claim.claimToken());
        } catch (RuntimeException exception) {
            String errorCode = safeErrorCode(exception);
            // 记录稳定错误码和 Kafka 物理身份，便于从运行日志定位重试原因；不输出原始业务载荷。
            log.warn("Ingestion accepted event processing failed: topic={}, partition={}, offset={}, eventId={}, errorCode={}, exceptionType={}",
                    record.topic(), record.partition(), record.offset(), eventId, errorCode,
                    exception.getClass().getSimpleName(), exception);
            retryService.markRetry(identity, claim.claimToken(), "INGESTION_PROCESSING",
                    errorCode, retryDelay(claim.attemptCount()), maxAttempts);
            throw exception;
        }
        acknowledgment.acknowledge();
    }

    /**
     * <pre>
     * 转发达到普通处理重试上限的 Ingestion 原始记录
     * 用途：只有 DLT Broker 确认且转发账本持久化成功后，调用方才允许确认源 Offset。
     * </pre>
     */
    private void forwardToDeadLetter(
            ConsumerRecord<String, byte[]> record,
            TaskExecutionConsumerRetryService.RecordIdentity identity,
            String failureCategory,
            String errorCode) {
        if (!deadLetterService.forward(record, identity, failureCategory, errorCode, deadLetterTopic)) {
            throw new IllegalStateException("INGESTION_DLT_FORWARDING_CLAIM_BUSY");
        }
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
