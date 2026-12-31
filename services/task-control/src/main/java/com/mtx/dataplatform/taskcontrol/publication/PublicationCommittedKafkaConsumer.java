package com.mtx.dataplatform.taskcontrol.publication;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.taskcontrol.execution.KafkaRecordIdentityResolver;
import com.mtx.dataplatform.taskcontrol.execution.TaskExecutionConsumerRetryService;
import com.mtx.dataplatform.taskcontrol.execution.TaskExecutionDeadLetterService;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.support.Acknowledgment;
import org.springframework.stereotype.Component;

import java.time.Duration;

/** 消费 Publication COMMITTED 事件并创建美团 441 DWD 任务。 */
@Component
public class PublicationCommittedKafkaConsumer {

    private static final Logger log = LoggerFactory.getLogger(PublicationCommittedKafkaConsumer.class);

    private static final String DEFAULT_TOPIC = "dp.dataset.publication-committed.v1";
    private static final String DEFAULT_GROUP = "task-control.publication-committed";

    private final ObjectMapper objectMapper;
    private final KafkaRecordIdentityResolver identityResolver;
    private final TaskExecutionConsumerRetryService retryService;
    private final PublicationCommittedService publicationService;
    private final TaskExecutionDeadLetterService deadLetterService;
    private final String deadLetterTopic;
    private final String leaseOwner;
    private final int maxAttempts;
    private final Duration leaseDuration;

    @Value("${task-control.kafka.publication-committed-listener.group-id:" + DEFAULT_GROUP + "}")
    private String consumerGroup = DEFAULT_GROUP;

    public PublicationCommittedKafkaConsumer(
            ObjectMapper objectMapper,
            KafkaRecordIdentityResolver identityResolver,
            TaskExecutionConsumerRetryService retryService,
            PublicationCommittedService publicationService,
            TaskExecutionDeadLetterService deadLetterService,
            @Value("${task-control.kafka.publication-committed-dlt.topic:"
                    + "dp.dataset.publication-committed-dead-letter.v1}") String deadLetterTopic,
            @Value("${task-control.kafka.consumer-instance-id:${HOSTNAME:task-control}}") String leaseOwner,
            @Value("${task-control.kafka.retry.max-attempts:5}") int maxAttempts,
            @Value("${task-control.kafka.retry.lease-duration:2m}") Duration leaseDuration) {
        this.objectMapper = objectMapper;
        this.identityResolver = identityResolver;
        this.retryService = retryService;
        this.publicationService = publicationService;
        this.deadLetterService = deadLetterService;
        this.deadLetterTopic = deadLetterTopic;
        this.leaseOwner = leaseOwner;
        this.maxAttempts = maxAttempts;
        this.leaseDuration = leaseDuration;
        if (maxAttempts < 1 || leaseDuration == null || leaseDuration.isZero() || leaseDuration.isNegative()
                || deadLetterTopic == null || deadLetterTopic.isBlank()) {
            throw new IllegalArgumentException("Invalid publication Kafka retry configuration");
        }
    }

    @KafkaListener(
            topics = "${task-control.kafka.publication-committed-listener.topic:" + DEFAULT_TOPIC + "}",
            groupId = "${task-control.kafka.publication-committed-listener.group-id:" + DEFAULT_GROUP + "}",
            concurrency = "${task-control.kafka.publication-committed-listener.concurrency:3}",
            autoStartup = "${task-control.kafka.publication-committed-listener.auto-startup:true}",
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
                // 业务服务在 Inbox 事务中再次校验 Claim Token。
            }
            case "DLT_PENDING" -> {
                forwardToDeadLetter(record, identity, "PUBLICATION_PROCESSING", "RETRY_EXHAUSTED");
                acknowledgment.acknowledge();
                return;
            }
            case "BUSY", "NOT_DUE" ->
                    throw new IllegalStateException("PUBLICATION_RECORD_" + claim.status());
            default -> throw new IllegalStateException("UNKNOWN_PUBLICATION_RETRY_CLAIM_STATUS");
        }

        try {
            publicationService.processClaimed(record.value(), identity, claim.claimToken());
        } catch (RuntimeException exception) {
            String errorCode = safeErrorCode(exception);
            log.warn("Publication committed event processing failed: topic={}, partition={}, offset={}, eventId={}, errorCode={}, exceptionType={}",
                    record.topic(), record.partition(), record.offset(), eventId, errorCode,
                    exception.getClass().getSimpleName(), exception);
            retryService.markRetry(identity, claim.claimToken(), "PUBLICATION_PROCESSING",
                    errorCode, retryDelay(claim.attemptCount()), maxAttempts);
            throw exception;
        }
        acknowledgment.acknowledge();
    }

    private void forwardToDeadLetter(
            ConsumerRecord<String, byte[]> record,
            TaskExecutionConsumerRetryService.RecordIdentity identity,
            String failureCategory,
            String errorCode) {
        if (!deadLetterService.forward(record, identity, failureCategory, errorCode, deadLetterTopic)) {
            throw new IllegalStateException("PUBLICATION_DLT_FORWARDING_CLAIM_BUSY");
        }
    }

    private String extractEventId(byte[] value) {
        if (value == null || value.length == 0) {
            return null;
        }
        try {
            JsonNode root = objectMapper.readTree(value);
            JsonNode id = root == null ? null : root.get("eventId");
            if (id != null && id.isTextual() && !id.asText().isBlank() && id.asText().length() <= 64) {
                return id.asText();
            }
        } catch (Exception ignored) {
            // 非法 JSON 仍按 Kafka 物理身份进入 Retry Ledger。
        }
        return null;
    }

    private static String safeErrorCode(Throwable throwable) {
        String message = throwable.getMessage();
        if (message != null && message.matches("[A-Z][A-Z0-9_.-]{0,127}")) {
            return message;
        }
        return throwable instanceof IllegalArgumentException
                ? "INVALID_PUBLICATION_EVENT" : "PUBLICATION_PROCESSING_ERROR";
    }

    private static Duration retryDelay(int attempt) {
        long seconds = Math.min(30L, 1L << Math.min(5, Math.max(0, attempt - 1)));
        return Duration.ofSeconds(seconds);
    }
}
