package com.mtx.dataplatform.taskcontrol.execution;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.TaskExecutionResultPayload;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.support.Acknowledgment;
import org.springframework.stereotype.Component;

import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Iterator;
import java.util.Set;

/**
 * <pre>
 * Task Execution Result Kafka 消费器
 * 用途：校验 Worker Runtime 发送的执行结果事件，并驱动 Task Control 接收流程。
 * 1. 校验 Envelope、事件类型、Schema、Kafka Key 与业务 Payload 的一致性。
 * 2. 使用 Kafka Cluster ID、Topic ID、Partition、Offset 标识物理记录并领取重试租约。
 * 3. 业务事务提交后确认源 Offset；超过重试上限时，只有 DLT Broker 确认及 Ledger 落库后才确认。
 * 4. 本组件负责消息适配，不直接拥有 Task 状态规则或 Publication 权限。
 * </pre>
 */
@Component
public class TaskExecutionResultKafkaConsumer {

    private static final String SUCCEEDED_TOPIC = "dp.task.execution-succeeded.v1";
    private static final String FAILED_TOPIC = "dp.task.execution-failed.v1";
    private static final String SUCCEEDED_TYPE = "task.execution.succeeded";
    private static final String FAILED_TYPE = "task.execution.failed";
    private static final String CONSUMER_GROUP = "task-control.task-execution-results";

    private final ObjectMapper objectMapper;
    private final KafkaRecordIdentityResolver identityResolver;
    private final TaskExecutionConsumerRetryService retryService;
    private final TaskExecutionInboxService inboxService;
    private final TaskExecutionDeadLetterService deadLetterService;
    private final String leaseOwner;
    private final int maxAttempts;
    private final Duration leaseDuration;

    public TaskExecutionResultKafkaConsumer(
            ObjectMapper objectMapper,
            KafkaRecordIdentityResolver identityResolver,
            TaskExecutionConsumerRetryService retryService,
            TaskExecutionInboxService inboxService,
            TaskExecutionDeadLetterService deadLetterService,
            @Value("${task-control.kafka.consumer-instance-id:${HOSTNAME:task-control}}") String leaseOwner,
            @Value("${task-control.kafka.retry.max-attempts:5}") int maxAttempts,
            @Value("${task-control.kafka.retry.lease-duration:2m}") Duration leaseDuration) {
        this.objectMapper = objectMapper;
        this.identityResolver = identityResolver;
        this.retryService = retryService;
        this.inboxService = inboxService;
        this.deadLetterService = deadLetterService;
        this.leaseOwner = leaseOwner;
        this.maxAttempts = maxAttempts;
        this.leaseDuration = leaseDuration;
        if (maxAttempts < 1 || leaseDuration.isNegative() || leaseDuration.isZero()) {
            throw new IllegalArgumentException("Invalid Task Control Kafka retry configuration");
        }
    }

    @KafkaListener(
            topics = {SUCCEEDED_TOPIC, FAILED_TOPIC},
            groupId = CONSUMER_GROUP,
            containerFactory = "kafkaListenerContainerFactory")
    /**
     * <pre>
     * 消费一条 Worker Execution Result 记录。
 * 用途：说明该功能的职责及其关键约束。
     * 1. 解析并校验事件封套及 Kafka 物理记录身份。
     * 2. 领取 Retry Ledger Claim，再执行 Inbox 与 Task 状态判定。
     * 3. 仅在本地事务提交后确认 Offset；失败记录按租约和 DLT 状态恢复。
     * </pre>
     */
    public void consume(ConsumerRecord<String, byte[]> record, Acknowledgment acknowledgment) {
        String expectedType = switch (record.topic()) {
            case SUCCEEDED_TOPIC -> SUCCEEDED_TYPE;
            case FAILED_TOPIC -> FAILED_TYPE;
            default -> throw new IllegalArgumentException("UNSUPPORTED_TASK_RESULT_TOPIC");
        };

        Envelope envelope = null;
        String eventId = null;
        try {
            JsonNode root = objectMapper.readTree(record.value());
            if (root != null && root.isObject() && root.path("eventId").isTextual()) {
                eventId = root.path("eventId").asText();
            }
            envelope = validateEnvelope(root, expectedType);
            eventId = envelope.eventId();
        } catch (Exception exception) {
            processInvalidRecord(record, eventId, exception, acknowledgment);
            return;
        }

        String taskId = envelope.payload().taskId();
        if (record.key() == null || !record.key().equals(taskId)) {
            processInvalidRecord(record, eventId,
                    new IllegalArgumentException("KAFKA_KEY_TASK_ID_MISMATCH"), acknowledgment);
            return;
        }

        KafkaRecordIdentityResolver.KafkaPhysicalIdentity physical =
                identityResolver.resolve(record.topic());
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
                // Continue with the current durable claim.
            }
            case "DLT_PENDING" -> {
                forwardToDeadLetter(record, identity, "CONSUMER_PROCESSING", "RETRY_EXHAUSTED");
                acknowledgment.acknowledge();
                return;
            }
            case "BUSY", "NOT_DUE" ->
                    throw new IllegalStateException("TASK_RESULT_RECORD_" + claim.status());
            default -> throw new IllegalStateException("UNKNOWN_RETRY_CLAIM_STATUS");
        }

        try {
            String digest = sha256(record.value());
            inboxService.processClaimed(eventId, envelope.eventType(), envelope.schemaVersion(),
                    record.topic(), record.partition(), record.offset(), taskId, digest,
                    envelope.payload(), identity, claim.claimToken());
            acknowledgment.acknowledge();
        } catch (RuntimeException exception) {
            retryService.markRetry(identity, claim.claimToken(),
                    "CONSUMER_PROCESSING", safeErrorCode(exception),
                    retryDelay(claim.attemptCount()), maxAttempts);
            throw exception;
        }
    }

    private void processInvalidRecord(ConsumerRecord<String, byte[]> record,
                                      String eventId, Exception cause,
                                      Acknowledgment acknowledgment) {
        KafkaRecordIdentityResolver.KafkaPhysicalIdentity physical =
                identityResolver.resolve(record.topic());
        var identity = new TaskExecutionConsumerRetryService.RecordIdentity(
                CONSUMER_GROUP, physical.clusterId(), physical.topicId(), record.topic(),
                record.partition(), record.offset(), eventId);
        var claim = retryService.claim(identity, leaseOwner, leaseDuration, maxAttempts);

        if ("DLT_PENDING".equals(claim.status())) {
            forwardToDeadLetter(record, identity, "INVALID_EVENT", safeErrorCode(cause));
            acknowledgment.acknowledge();
            return;
        }
        if (!"CLAIMED".equals(claim.status())) {
            throw new IllegalStateException("INVALID_TASK_RESULT_RECORD_" + claim.status(), cause);
        }

        String errorCode = safeErrorCode(cause);
        retryService.markRetry(identity, claim.claimToken(), "INVALID_EVENT",
                errorCode, retryDelay(claim.attemptCount()), maxAttempts);
        if (claim.attemptCount() >= maxAttempts) {
            forwardToDeadLetter(record, identity, "INVALID_EVENT", errorCode);
            acknowledgment.acknowledge();
            return;
        }
        throw new IllegalStateException("INVALID_TASK_RESULT_RECORD", cause);
    }

    private void forwardToDeadLetter(
            ConsumerRecord<String, byte[]> record,
            TaskExecutionConsumerRetryService.RecordIdentity identity,
            String failureCategory,
            String errorCode) {
        if (!deadLetterService.forward(record, identity, failureCategory, errorCode)) {
            throw new IllegalStateException("DLT_FORWARDING_CLAIM_BUSY");
        }
    }

    private Envelope validateEnvelope(JsonNode root, String expectedType) {
        if (root == null || !root.isObject()) {
            throw new IllegalArgumentException("EVENT_ENVELOPE_MUST_BE_OBJECT");
        }
        String eventId = requiredText(root, "eventId", 64);
        if (!eventId.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")) {
            throw new IllegalArgumentException("INVALID_EVENT_ID");
        }
        String eventType = requiredText(root, "eventType", 96);
        if (!expectedType.equals(eventType)) {
            throw new IllegalArgumentException("EVENT_TYPE_TOPIC_MISMATCH");
        }
        if (!root.has("schemaVersion") || !root.get("schemaVersion").canConvertToInt()
                || root.get("schemaVersion").intValue() != 1) {
            throw new IllegalArgumentException("UNSUPPORTED_EVENT_SCHEMA_VERSION");
        }
        requiredText(root, "producer", 128);
        requiredText(root, "subject", 256);
        String correlationId = requiredText(root, "correlationId", 128);
        if (!correlationId.matches("[A-Za-z0-9._:-]{1,128}")) {
            throw new IllegalArgumentException("INVALID_CORRELATION_ID");
        }
        parseInstant(root, "occurredAt");
        parseInstant(root, "createdAt");
        if (root.has("causationId") && !root.get("causationId").isNull()
                && (!root.get("causationId").isTextual() || root.get("causationId").asText().isBlank())) {
            throw new IllegalArgumentException("INVALID_CAUSATION_ID");
        }
        if (!"worker-runtime".equals(root.get("producer").asText())) {
            throw new IllegalArgumentException("UNEXPECTED_EVENT_PRODUCER");
        }
        JsonNode payloadNode = root.get("payload");
        if (payloadNode == null || !payloadNode.isObject()) {
            throw new IllegalArgumentException("EVENT_PAYLOAD_MUST_BE_OBJECT");
        }
        TaskExecutionResultPayload payload = parsePayload(payloadNode, expectedType);
        if (!("task/" + payload.taskId()).equals(root.get("subject").asText())) {
            throw new IllegalArgumentException("EVENT_SUBJECT_TASK_ID_MISMATCH");
        }
        return new Envelope(eventId, eventType, 1, payload);
    }

    private TaskExecutionResultPayload parsePayload(JsonNode node, String eventType) {
        Set<String> allowed = eventType.equals(SUCCEEDED_TYPE)
                ? Set.of("taskId", "attemptId", "fencingToken", "outputManifestRef", "resultDigest")
                : Set.of("taskId", "attemptId", "fencingToken", "failureCategory", "safeErrorCode");
        Iterator<String> fields = node.fieldNames();
        while (fields.hasNext()) {
            if (!allowed.contains(fields.next())) {
                throw new IllegalArgumentException("UNEXPECTED_EVENT_PAYLOAD_FIELD");
            }
        }
        String taskId = requiredText(node, "taskId", 64);
        String attemptId = requiredText(node, "attemptId", 64);
        JsonNode token = node.get("fencingToken");
        if (token == null || !token.isIntegralNumber() || !token.canConvertToLong() || token.longValue() < 1) {
            throw new IllegalArgumentException("INVALID_FENCING_TOKEN");
        }
        if (eventType.equals(SUCCEEDED_TYPE)) {
            String manifest = requiredText(node, "outputManifestRef", 512);
            String digest = requiredText(node, "resultDigest", 64);
            if (!digest.matches("[0-9a-fA-F]{64}")) {
                throw new IllegalArgumentException("INVALID_RESULT_DIGEST");
            }
            return new TaskExecutionResultPayload(taskId, attemptId, token.longValue(),
                    manifest, digest, null, null);
        }
        String category = requiredText(node, "failureCategory", 64);
        String errorCode = requiredText(node, "safeErrorCode", 128);
        if (!category.matches("[A-Z][A-Z0-9_]{0,63}")
                || !errorCode.matches("[A-Z][A-Z0-9_.-]{0,127}")) {
            throw new IllegalArgumentException("INVALID_FAILURE_DIAGNOSTIC");
        }
        return new TaskExecutionResultPayload(taskId, attemptId, token.longValue(),
                null, null, category, errorCode);
    }

    private static Instant parseInstant(JsonNode object, String field) {
        String value = requiredText(object, field, 64);
        try {
            return Instant.parse(value);
        } catch (RuntimeException exception) {
            throw new IllegalArgumentException("INVALID_" + field.toUpperCase(), exception);
        }
    }

    private static String requiredText(JsonNode object, String field, int maxLength) {
        JsonNode value = object.get(field);
        if (value == null || !value.isTextual() || value.asText().isBlank()
                || value.asText().length() > maxLength) {
            throw new IllegalArgumentException("INVALID_" + field.toUpperCase());
        }
        return value.asText();
    }

    private static String safeErrorCode(Throwable throwable) {
        if (throwable instanceof com.fasterxml.jackson.core.JsonProcessingException) {
            return "MALFORMED_EVENT_JSON";
        }
        String message = throwable.getMessage();
        if (message != null && message.matches("[A-Z][A-Z0-9_.-]{0,127}")) {
            return message;
        }
        return throwable instanceof IllegalArgumentException
                ? "INVALID_EVENT"
                : "CONSUMER_PROCESSING_ERROR";
    }

    private static Duration retryDelay(int attempt) {
        long seconds = Math.min(30L, 1L << Math.min(5, Math.max(0, attempt - 1)));
        return Duration.ofSeconds(seconds);
    }

    private static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (Exception exception) {
            throw new IllegalStateException("SHA256_UNAVAILABLE", exception);
        }
    }

    private record Envelope(String eventId, String eventType, int schemaVersion,
                            TaskExecutionResultPayload payload) {
    }
}
