package com.mtx.dataplatform.taskcontrol.publication;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.TaskExecutionRequestedPayload;
import com.mtx.dataplatform.contracts.ods.OdsRowReference;
import com.mtx.dataplatform.taskcontrol.execution.TaskExecutionConsumerRetryService;
import com.mtx.dataplatform.taskcontrol.execution.TaskExecutionService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * 将美团 441 ODS Publication COMMITTED 转为既有 {@code MEITUAN_ORDER_DWD_TRANSFORM} 任务。
 *
 * <p>幂等主键是 {@code publication_id}：重复通知、Outbox 重投与进程恢复不得再建任务。
 * 不替代手工 {@code POST /internal/tasks}。</p>
 */
@Service
public class PublicationCommittedService {

    static final String DWD_TASK_TYPE = "MEITUAN_ORDER_DWD_TRANSFORM";
    static final String MEITUAN_ORDER_ODS_DATASET_ID = "dataset.example.meituan-order";
    static final String MEITUAN_ORDER_ODS_TABLE = "ods_meituan_order";

    private final ObjectMapper objectMapper;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transaction;
    private final TaskExecutionService taskExecutionService;
    private final TaskExecutionConsumerRetryService retryService;
    private final String pipelineId;
    private final String pipelineVersion;

    public PublicationCommittedService(
            ObjectMapper objectMapper,
            JdbcTemplate jdbc,
            TransactionTemplate transaction,
            TaskExecutionService taskExecutionService,
            TaskExecutionConsumerRetryService retryService,
            @Value("${task-control.meituan-order-dwd.pipeline-id:}") String pipelineId,
            @Value("${task-control.meituan-order-dwd.pipeline-version:v1}") String pipelineVersion) {
        this.objectMapper = objectMapper;
        this.jdbc = jdbc;
        this.transaction = transaction;
        this.taskExecutionService = taskExecutionService;
        this.retryService = retryService;
        this.pipelineId = pipelineId;
        this.pipelineVersion = pipelineVersion;
    }

    public ProcessResult process(byte[] rawMessage) {
        return processInternal(rawMessage, null, 0L);
    }

    public ProcessResult processClaimed(
            byte[] rawMessage,
            TaskExecutionConsumerRetryService.RecordIdentity identity,
            long claimToken) {
        Objects.requireNonNull(identity, "identity");
        if (claimToken < 1) {
            throw new IllegalArgumentException("claimToken must be positive");
        }
        return processInternal(rawMessage, identity, claimToken);
    }

    private ProcessResult processInternal(
            byte[] rawMessage,
            TaskExecutionConsumerRetryService.RecordIdentity identity,
            long claimToken) {
        if (rawMessage == null || rawMessage.length == 0) {
            throw new IllegalArgumentException("event body is required");
        }
        final JsonNode envelope;
        try {
            envelope = objectMapper.readTree(rawMessage);
        } catch (Exception exception) {
            throw new IllegalArgumentException("PUBLICATION_EVENT_INVALID_JSON", exception);
        }
        String eventId = text(envelope, "eventId");
        String eventType = text(envelope, "eventType");
        int schemaVersion = envelope.path("schemaVersion").asInt(-1);
        if (!"dataset.publication.committed".equals(eventType) || schemaVersion != 1) {
            throw new IllegalArgumentException("PUBLICATION_EVENT_TYPE_OR_VERSION_UNSUPPORTED");
        }
        if (!isUuid(eventId)) {
            throw new IllegalArgumentException("eventId must be a UUID");
        }
        JsonNode payload = envelope.path("payload");
        String publicationId = text(payload, "publicationId");
        String datasetId = text(payload, "datasetId");
        String odsRowRef = text(payload, "odsRowRef");
        if (!MEITUAN_ORDER_ODS_DATASET_ID.equals(datasetId)) {
            throw new IllegalStateException("PUBLICATION_DATASET_NOT_MEITUAN_ORDER_ODS");
        }
        OdsRowReference.parse(odsRowRef, Set.of(MEITUAN_ORDER_ODS_TABLE));
        if (pipelineId == null || pipelineId.isBlank() || !isUuid(pipelineId)
                || pipelineVersion == null || !pipelineVersion.matches("v[1-9][0-9]{0,18}")) {
            throw new IllegalStateException("MEITUAN_ORDER_DWD_ROUTE_NOT_CONFIGURED");
        }

        String digest = sha256(rawMessage);
        List<String> existingDigests = jdbc.queryForList(
                "SELECT message_sha256 FROM task_publication_committed_inbox WHERE event_id = ?",
                String.class, eventId);
        if (!existingDigests.isEmpty()) {
            if (!Objects.equals(existingDigests.get(0), digest)) {
                throw new IllegalStateException("EVENT_ID_PAYLOAD_CONFLICT");
            }
            if (identity != null) {
                transaction.executeWithoutResult(status -> {
                    retryService.assertClaimCurrentInTransaction(identity, claimToken);
                    retryService.markProcessedInTransaction(identity, claimToken);
                });
            }
            return new ProcessResult("DUPLICATE", null);
        }

        String correlationId = envelope.path("correlationId").isMissingNode()
                || envelope.path("correlationId").isNull() ? publicationId : envelope.path("correlationId").asText();
        String inputVersion = sha256(odsRowRef.getBytes(StandardCharsets.UTF_8));
        return transaction.execute(status -> {
            if (identity != null) {
                retryService.assertClaimCurrentInTransaction(identity, claimToken);
            }
            try {
                jdbc.update("""
                        INSERT INTO task_publication_committed_inbox
                        (event_id, message_sha256, publication_id, dataset_id, ods_row_ref,
                         disposition, received_at)
                        VALUES (?, ?, ?, ?, ?, 'PROCESSING', UTC_TIMESTAMP(6))
                        """, eventId, digest, publicationId, datasetId, odsRowRef);
            } catch (org.springframework.dao.DuplicateKeyException duplicateKey) {
                String existingDigest = null;
                try {
                    existingDigest = jdbc.queryForObject(
                            "SELECT message_sha256 FROM task_publication_committed_inbox WHERE event_id = ? FOR UPDATE",
                            String.class, eventId);
                } catch (org.springframework.dao.EmptyResultDataAccessException ignored) {
                    // publication_id 被另一个 eventId 占用。
                }
                if (existingDigest == null) {
                    return duplicateByPublicationId(publicationId, identity, claimToken, duplicateKey);
                }
                if (!Objects.equals(existingDigest, digest)) {
                    throw new IllegalStateException("EVENT_ID_PAYLOAD_CONFLICT", duplicateKey);
                }
                if (identity != null) {
                    retryService.markProcessedInTransaction(identity, claimToken);
                }
                return new ProcessResult("DUPLICATE", null);
            }

            var command = new TaskExecutionService.TaskCreationCommand(
                    DWD_TASK_TYPE,
                    pipelineId,
                    pipelineVersion,
                    List.of(new TaskExecutionRequestedPayload.ImmutableReference(odsRowRef, inputVersion)),
                    List.of(),
                    correlationId);
            TaskExecutionService.TaskAssignment assignment = taskExecutionService.createTask(command);
            jdbc.update("""
                    UPDATE task_publication_committed_inbox
                    SET task_id = ?, disposition = 'TASK_CREATED', processed_at = UTC_TIMESTAMP(6)
                    WHERE event_id = ?
                    """, assignment.taskId(), eventId);
            if (identity != null) {
                retryService.markProcessedInTransaction(identity, claimToken);
            }
            return new ProcessResult("TASK_CREATED", assignment.taskId());
        });
    }

    /**
     * publication_id 唯一键冲突：仅 TASK_CREATED 且 task_id 非空才视为成功幂等；
     * PROCESSING、task_id 为空或其他非终态不得 ACK。
     */
    private ProcessResult duplicateByPublicationId(
            String publicationId,
            TaskExecutionConsumerRetryService.RecordIdentity identity,
            long claimToken,
            org.springframework.dao.DuplicateKeyException duplicateKey) {
        List<InboxConflictRow> rows = jdbc.query("""
                SELECT disposition, task_id
                FROM task_publication_committed_inbox
                WHERE publication_id = ?
                FOR UPDATE
                """, (rs, rowNum) -> new InboxConflictRow(
                rs.getString("disposition"), rs.getString("task_id")), publicationId);
        if (rows.isEmpty()) {
            throw duplicateKey;
        }
        InboxConflictRow existing = rows.getFirst();
        if ("TASK_CREATED".equals(existing.disposition())
                && existing.taskId() != null && !existing.taskId().isBlank()) {
            if (identity != null) {
                retryService.markProcessedInTransaction(identity, claimToken);
            }
            return new ProcessResult("DUPLICATE", existing.taskId());
        }
        throw new IllegalStateException("PUBLICATION_INBOX_NOT_TERMINAL", duplicateKey);
    }

    private record InboxConflictRow(String disposition, String taskId) {
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node == null ? null : node.get(field);
        if (value == null || !value.isTextual() || value.asText().isBlank()) {
            throw new IllegalArgumentException("Missing or invalid field: " + field);
        }
        return value.asText();
    }

    private static boolean isUuid(String value) {
        try {
            return value != null && UUID.fromString(value).toString().equalsIgnoreCase(value);
        } catch (IllegalArgumentException exception) {
            return false;
        }
    }

    private static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    public record ProcessResult(String disposition, String taskId) {
    }
}
