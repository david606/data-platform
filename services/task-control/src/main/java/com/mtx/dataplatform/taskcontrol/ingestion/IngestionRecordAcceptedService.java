package com.mtx.dataplatform.taskcontrol.ingestion;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.TaskExecutionRequestedPayload;
import com.mtx.dataplatform.taskcontrol.execution.TaskExecutionService;
import com.mtx.dataplatform.taskcontrol.execution.TaskExecutionConsumerRetryService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * 将已接收的 Ingestion 事件转为 Task。
 * Pipeline 远程校验先于本地事务；Inbox、Task、Attempt、上下文快照和执行请求 Outbox
 * 在 Task Control 的同一个 MySQL 事务中提交或回滚。
 */
@Service
public class IngestionRecordAcceptedService {
    private final ObjectMapper objectMapper;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transaction;
    private final TaskExecutionService taskExecutionService;
    private final PipelineVersionClient pipelineClient;
    private final IngestionSourceRoutes routes;
    private final TaskExecutionConsumerRetryService retryService;

    @Autowired
    public IngestionRecordAcceptedService(ObjectMapper objectMapper, JdbcTemplate jdbc,
            TransactionTemplate transaction, TaskExecutionService taskExecutionService,
            PipelineVersionClient pipelineClient, IngestionSourceRoutes routes,
            TaskExecutionConsumerRetryService retryService) {
        this.objectMapper = objectMapper;
        this.jdbc = jdbc;
        this.transaction = transaction;
        this.taskExecutionService = taskExecutionService;
        this.pipelineClient = pipelineClient;
        this.routes = routes;
        this.retryService = retryService;
    }

    IngestionRecordAcceptedService(ObjectMapper objectMapper, JdbcTemplate jdbc,
            TransactionTemplate transaction, TaskExecutionService taskExecutionService,
            PipelineVersionClient pipelineClient, IngestionSourceRoutes routes) {
        this(objectMapper, jdbc, transaction, taskExecutionService, pipelineClient, routes, null);
    }

    public ProcessResult process(byte[] rawMessage) {
        return processInternal(rawMessage, null, 0L);
    }

    public ProcessResult processClaimed(byte[] rawMessage,
            TaskExecutionConsumerRetryService.RecordIdentity identity, long claimToken) {
        if (retryService == null) throw new IllegalStateException("INGESTION_RETRY_SERVICE_NOT_CONFIGURED");
        Objects.requireNonNull(identity, "identity");
        if (claimToken < 1) throw new IllegalArgumentException("claimToken must be positive");
        return processInternal(rawMessage, identity, claimToken);
    }

    private ProcessResult processInternal(byte[] rawMessage,
            TaskExecutionConsumerRetryService.RecordIdentity identity, long claimToken) {
        if (rawMessage == null || rawMessage.length == 0) throw new IllegalArgumentException("event body is required");
        final JsonNode envelope;
        try {
            envelope = objectMapper.readTree(rawMessage);
        } catch (Exception exception) {
            throw new IllegalArgumentException("INGESTION_EVENT_INVALID_JSON", exception);
        }

        String eventId = text(envelope, "eventId");
        String eventType = text(envelope, "eventType");
        int schemaVersion = envelope.path("schemaVersion").asInt(-1);
        if (!"ingestion.record.accepted".equals(eventType) || schemaVersion != 1) {
            throw new IllegalArgumentException("INGESTION_EVENT_TYPE_OR_VERSION_UNSUPPORTED");
        }
        JsonNode payload = envelope.path("payload");
        String recordId = text(payload, "ingestionRecordId");
        String sourceId = text(payload, "sourceId");
        String sourceInstanceId = text(payload, "sourceInstanceId");
        String sourceEventId = text(payload, "sourceEventId");
        String payloadSha256 = text(payload, "payloadSha256");
        String rawPayloadRef = text(payload, "rawPayloadRef");
        if (!isUuid(recordId) || !payloadSha256.matches("[0-9a-f]{64}")
                // sourceId 口径与配置侧共用同一常量：配置 key 与事件正文必须用同一规则，否则永远匹配不上。
                || !IngestionSourceRoutes.SOURCE_ID_PATTERN.matcher(sourceId).matches()
                || !sourceInstanceId.matches("[A-Za-z0-9][A-Za-z0-9._:-]{0,127}")
                || !sourceEventId.matches("[A-Za-z0-9][A-Za-z0-9._:-]{0,127}")
                || !rawPayloadRef.equals("ingestion-record/" + recordId + "/raw-payload")) {
            throw new IllegalArgumentException("INGESTION_EVENT_PAYLOAD_INVALID");
        }
        if (!isUuid(eventId)) throw new IllegalArgumentException("eventId must be a UUID");

        String digest = sha256(rawMessage);
        // 已成功处理的重复事件必须可确认，即使其 Pipeline 版本后来已 RETIRED。
        // 此只读预检查不打开事务；并发首次投递仍由事务内唯一键和冲突判定兜底。
        List<String> existingDigests = jdbc.queryForList(
                "SELECT message_sha256 FROM task_ingestion_event_inbox WHERE event_id = ?",
                String.class, eventId);
        if (!existingDigests.isEmpty()) {
            if (!Objects.equals(existingDigests.get(0), digest)) {
                throw new IllegalStateException("EVENT_ID_PAYLOAD_CONFLICT");
            }
            if (identity != null) transaction.executeWithoutResult(status -> {
                retryService.assertClaimCurrentInTransaction(identity, claimToken);
                retryService.markProcessedInTransaction(identity, claimToken);
            });
            return new ProcessResult("DUPLICATE", null);
        }

        IngestionSourceRoutes.Route route = routes.getRoutes().get(sourceId);
        if (route == null) throw new IllegalStateException("INGESTION_SOURCE_ROUTE_NOT_CONFIGURED");
        requireRoute(route);
        // 远程调用不能与本地 MySQL 形成分布式事务；此处只保证创建前版本状态符合要求。
        pipelineClient.requirePublished(route.pipelineId(), route.pipelineVersion());

        String correlationId = envelope.path("correlationId").isMissingNode()
                || envelope.path("correlationId").isNull() ? null : envelope.path("correlationId").asText();
        return transaction.execute(status -> {
            if (identity != null) retryService.assertClaimCurrentInTransaction(identity, claimToken);
            try {
                // 只捕获唯一键冲突；INSERT IGNORE 会把截断等其他数据错误也降级为警告。
                jdbc.update("""
                        INSERT INTO task_ingestion_event_inbox
                        (event_id, message_sha256, ingestion_record_id, source_id, source_instance_id,
                         source_event_id, payload_sha256, raw_payload_ref, disposition, received_at)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, 'PROCESSING', UTC_TIMESTAMP(6))
                        """, eventId, digest, recordId, sourceId, sourceInstanceId,
                        sourceEventId, payloadSha256, rawPayloadRef);
            } catch (org.springframework.dao.DuplicateKeyException duplicateKey) {
                String existingDigest = null;
                try {
                    existingDigest = jdbc.queryForObject(
                            "SELECT message_sha256 FROM task_ingestion_event_inbox WHERE event_id = ? FOR UPDATE",
                            String.class, eventId);
                } catch (org.springframework.dao.EmptyResultDataAccessException ignored) {
                    // 同一个 ingestionRecordId 被另一个 eventId 占用，不能误判为重复投递。
                }
                if (existingDigest == null) {
                    Integer recordExists = jdbc.queryForObject(
                            "SELECT COUNT(*) FROM task_ingestion_event_inbox WHERE ingestion_record_id = ? FOR UPDATE",
                            Integer.class, recordId);
                    if (recordExists != null && recordExists > 0) {
                        throw new IllegalStateException("INGESTION_RECORD_ALREADY_CLAIMED_BY_DIFFERENT_EVENT", duplicateKey);
                    }
                    throw duplicateKey;
                }
                if (!Objects.equals(existingDigest, digest)) {
                    throw new IllegalStateException("EVENT_ID_PAYLOAD_CONFLICT", duplicateKey);
                }
                if (identity != null) retryService.markProcessedInTransaction(identity, claimToken);
                return new ProcessResult("DUPLICATE", null);
            }

            var command = new TaskExecutionService.TaskCreationCommand(route.taskType(),
                    route.pipelineId(), route.pipelineVersion(),
                    List.of(new TaskExecutionRequestedPayload.ImmutableReference(rawPayloadRef, payloadSha256)),
                    List.of(), correlationId);
            TaskExecutionService.TaskAssignment assignment = taskExecutionService.createTask(command);
            jdbc.update("""
                    UPDATE task_ingestion_event_inbox
                    SET task_id = ?, disposition = 'TASK_CREATED', processed_at = UTC_TIMESTAMP(6)
                    WHERE event_id = ?
                    """, assignment.taskId(), eventId);
            if (identity != null) retryService.markProcessedInTransaction(identity, claimToken);
            return new ProcessResult("TASK_CREATED", assignment.taskId());
        });
    }

    private static void requireRoute(IngestionSourceRoutes.Route route) {
        // 与启动期校验共用同一份契约：任一侧漂移都会让「启动能过、运行被拒」重现。
        if (!IngestionSourceRouteContract.isPipelineId(route.pipelineId())
                || !IngestionSourceRouteContract.isPipelineVersion(route.pipelineVersion())
                || !IngestionSourceRouteContract.isTaskType(route.taskType())) {
            throw new IllegalStateException("INGESTION_SOURCE_ROUTE_INVALID");
        }
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node == null ? null : node.get(field);
        if (value == null || !value.isTextual() || value.asText().isBlank()) {
            throw new IllegalArgumentException("Missing or invalid field: " + field);
        }
        return value.asText();
    }

    private static boolean isUuid(String value) {
        try { return value != null && UUID.fromString(value).toString().equalsIgnoreCase(value); }
        catch (IllegalArgumentException exception) { return false; }
    }

    private static String sha256(byte[] bytes) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)); }
        catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }

    public record ProcessResult(String disposition, String taskId) {}
}
