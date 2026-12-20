package com.mtx.dataplatform.taskcontrol.execution;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.PlatformEventEnvelope;
import com.mtx.dataplatform.contracts.TaskExecutionRequestedPayload;
import com.mtx.dataplatform.contracts.TaskExecutionResultPayload;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * <pre>
 * Task Execution 状态服务
 * 用途：维护 Task、Attempt、Fencing Token、固定执行上下文和 Accepted Result 的权威状态。
 * Task/Attempt、上下文快照与 Execution Request Outbox 在同一数据库事务提交。
 * </pre>
 */
@Service
public class TaskExecutionService {
    /**
     * 执行请求 Topic。
     *
     * <p>默认值与生产契约一致；通过 {@code task-control.kafka.execution-requested-topic}
     * 覆盖，使隔离部署（独立 Topic）不必共享正式消费组。发布器与写入方使用同一属性，
     * 因此 Outbox 记录与实际投递目标不会漂移。</p>
     */
    static final String DEFAULT_EXECUTION_REQUEST_TOPIC = "dp.task.execution-requested.v1";

    private final JdbcTemplate jdbcTemplate;
    private final TransactionTemplate transactionTemplate;
    private final ObjectMapper objectMapper;
    private final String executionRequestTopic;

    public TaskExecutionService(JdbcTemplate jdbcTemplate, TransactionTemplate transactionTemplate,
                                ObjectMapper objectMapper,
                                @Value("${task-control.kafka.execution-requested-topic:"
                                        + DEFAULT_EXECUTION_REQUEST_TOPIC + "}") String executionRequestTopic) {
        this.jdbcTemplate = jdbcTemplate;
        this.transactionTemplate = transactionTemplate;
        this.objectMapper = objectMapper;
        if (executionRequestTopic == null || executionRequestTopic.isBlank()) {
            throw new IllegalArgumentException("task-control.kafka.execution-requested-topic must not be blank");
        }
        this.executionRequestTopic = executionRequestTopic;
    }

    public TaskAssignment createTask(TaskCreationCommand command) {
        validate(command);
        return transactionTemplate.execute(status -> {
            String taskId = id();
            String attemptId = id();
            String eventId = UUID.randomUUID().toString();
            Instant createdAt = databaseNow();
            String correlationId = command.correlationId() == null || command.correlationId().isBlank()
                    ? UUID.randomUUID().toString() : command.correlationId();

            jdbcTemplate.update("""
                    INSERT INTO task_instance (task_id, task_type, status, current_attempt_id,
                        current_fencing_token, created_at, updated_at)
                    VALUES (?, ?, 'RUNNING', ?, 1, UTC_TIMESTAMP(6), UTC_TIMESTAMP(6))
                    """, taskId, command.taskType(), attemptId);
            jdbcTemplate.update("""
                    INSERT INTO task_attempt (attempt_id, task_id, fencing_token, status, created_at)
                    VALUES (?, ?, 1, 'RUNNING', UTC_TIMESTAMP(6))
                    """, attemptId, taskId);
            jdbcTemplate.update("""
                    INSERT INTO task_execution_context_snapshot (task_id, pipeline_id, pipeline_version,
                        input_refs_json, resource_refs_json, correlation_id, created_at)
                    VALUES (?, ?, ?, ?, ?, ?, UTC_TIMESTAMP(6))
                    """, taskId, command.pipelineId(), command.pipelineVersion(),
                    writeJson(command.inputRefs()), writeJson(command.resourceRefs()), correlationId);

            TaskExecutionRequestedPayload payload = new TaskExecutionRequestedPayload(taskId, attemptId, 1L,
                    command.taskType(), command.pipelineId(), command.pipelineVersion(),
                    command.inputRefs(), command.resourceRefs());
            PlatformEventEnvelope<TaskExecutionRequestedPayload> envelope = new PlatformEventEnvelope<>(
                    eventId, "task.execution.requested", 1, createdAt, createdAt,
                    "task-control", "task/" + taskId, correlationId, null, payload);
            insertOutbox(eventId, taskId, attemptId, 1L, correlationId, writeJson(envelope));
            return new TaskAssignment(taskId, attemptId, 1L, "RUNNING", eventId);
        });
    }

    public TaskAssignment allocateNextAttempt(String taskId) {
        requireText(taskId, "taskId");
        return transactionTemplate.execute(status -> {
            TaskRow task = lockTask(taskId);
            if (!"RUNNING".equals(task.status())) throw new IllegalStateException("Task is not eligible for another attempt");
            ContextSnapshot context = loadContext(taskId);
            long nextToken = Math.addExact(task.fencingToken(), 1L);
            String nextAttemptId = id();
            String eventId = UUID.randomUUID().toString();
            Instant createdAt = databaseNow();

            jdbcTemplate.update("""
                    UPDATE task_attempt SET status = 'SUPERSEDED'
                    WHERE task_id = ? AND attempt_id = ? AND status = 'RUNNING'
                    """, taskId, task.attemptId());
            jdbcTemplate.update("""
                    INSERT INTO task_attempt (attempt_id, task_id, fencing_token, status, created_at)
                    VALUES (?, ?, ?, 'RUNNING', UTC_TIMESTAMP(6))
                    """, nextAttemptId, taskId, nextToken);
            jdbcTemplate.update("""
                    UPDATE task_instance SET current_attempt_id = ?, current_fencing_token = ?,
                        updated_at = UTC_TIMESTAMP(6) WHERE task_id = ?
                    """, nextAttemptId, nextToken, taskId);

            TaskExecutionRequestedPayload payload = new TaskExecutionRequestedPayload(taskId, nextAttemptId,
                    nextToken, task.taskType(), context.pipelineId(), context.pipelineVersion(),
                    context.inputRefs(), context.resourceRefs());
            PlatformEventEnvelope<TaskExecutionRequestedPayload> envelope = new PlatformEventEnvelope<>(
                    eventId, "task.execution.requested", 1, createdAt, createdAt,
                    "task-control", "task/" + taskId, context.correlationId(), null, payload);
            insertOutbox(eventId, taskId, nextAttemptId, nextToken, context.correlationId(), writeJson(envelope));
            return new TaskAssignment(taskId, nextAttemptId, nextToken, "RUNNING", eventId);
        });
    }

    private void insertOutbox(String eventId, String taskId, String attemptId, long fencingToken,
                              String correlationId, String eventPayload) {
        jdbcTemplate.update("""
                INSERT INTO task_execution_request_outbox (event_id, event_type, topic, task_id,
                    attempt_id, fencing_token, correlation_id, kafka_key, event_payload,
                    delivery_status, attempt_count, next_attempt_at, created_at, updated_at)
                VALUES (?, 'task.execution.requested', ?, ?, ?, ?, ?, ?, ?, 'PENDING',
                    0, UTC_TIMESTAMP(6), UTC_TIMESTAMP(6), UTC_TIMESTAMP(6))
                """, eventId, executionRequestTopic, taskId, attemptId, fencingToken,
                correlationId, taskId, eventPayload);
    }

    private Instant databaseNow() {
        return jdbcTemplate.queryForObject("SELECT UTC_TIMESTAMP(6)", (rs, rowNum) -> rs.getTimestamp(1).toInstant());
    }

    private ContextSnapshot loadContext(String taskId) {
        return jdbcTemplate.query("""
                SELECT pipeline_id, pipeline_version, input_refs_json, resource_refs_json, correlation_id
                FROM task_execution_context_snapshot WHERE task_id = ?
                """, rs -> {
            if (!rs.next()) throw new IllegalStateException("TASK_EXECUTION_CONTEXT_MISSING");
            return new ContextSnapshot(rs.getString("pipeline_id"), rs.getString("pipeline_version"),
                    readReferences(rs.getString("input_refs_json")), readReferences(rs.getString("resource_refs_json")),
                    rs.getString("correlation_id"));
        }, taskId);
    }

    private List<TaskExecutionRequestedPayload.ImmutableReference> readReferences(String json) {
        try {
            return objectMapper.readValue(json, objectMapper.getTypeFactory().constructCollectionType(
                    List.class, TaskExecutionRequestedPayload.ImmutableReference.class));
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("TASK_EXECUTION_CONTEXT_CORRUPT", exception);
        }
    }

    private String writeJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("TASK_EXECUTION_EVENT_SERIALIZATION_FAILED", exception);
        }
    }

    private static void validate(TaskCreationCommand command) {
        if (command == null) throw new IllegalArgumentException("request is required");
        requireBoundedText(command.taskType(), "taskType", 64);
        requireBoundedText(command.pipelineId(), "pipelineId", 128);
        requireBoundedText(command.pipelineVersion(), "pipelineVersion", 128);
        if ("latest".equalsIgnoreCase(command.pipelineVersion()))
            throw new IllegalArgumentException("pipelineVersion must be immutable, not latest");
        validateReferences(command.inputRefs(), "inputRefs", true);
        validateReferences(command.resourceRefs(), "resourceRefs", false);
        if (command.correlationId() != null && !command.correlationId().isBlank()
                && !command.correlationId().matches("[A-Za-z0-9._:-]{1,128}"))
            throw new IllegalArgumentException("correlationId has an invalid format");
    }

    private static void validateReferences(List<TaskExecutionRequestedPayload.ImmutableReference> refs,
                                           String field, boolean required) {
        if (refs == null || (required && refs.isEmpty()))
            throw new IllegalArgumentException(field + (required ? " must contain at least one reference" : " is required"));
        for (var ref : refs) {
            if (ref == null) throw new IllegalArgumentException(field + " cannot contain null");
            requireBoundedText(ref.ref(), field + ".ref", 1024);
            requireBoundedText(ref.version(), field + ".version", 128);
            if ("latest".equalsIgnoreCase(ref.version()))
                throw new IllegalArgumentException(field + " versions must be immutable, not latest");
        }
    }

    private TaskRow lockTask(String taskId) {
        return jdbcTemplate.query("""
                SELECT current_attempt_id, current_fencing_token, status, task_type
                FROM task_instance WHERE task_id = ? FOR UPDATE
                """, rs -> {
            if (!rs.next()) throw new IllegalArgumentException("Task not found");
            return new TaskRow(rs.getString("current_attempt_id"), rs.getLong("current_fencing_token"),
                    rs.getString("status"), rs.getString("task_type"));
        }, taskId);
    }

    private AcceptedRow findAccepted(String taskId) {
        return jdbcTemplate.query("""
                SELECT attempt_id, outcome, output_manifest_ref, result_digest, failure_category, safe_error_code
                FROM task_accepted_execution_result WHERE task_id = ?
                """, rs -> rs.next() ? new AcceptedRow(rs.getString("attempt_id"), rs.getString("outcome"),
                rs.getString("output_manifest_ref"), rs.getString("result_digest"),
                rs.getString("failure_category"), rs.getString("safe_error_code")) : null, taskId);
    }

    public ResultDecision acceptResult(String eventId, String eventType, TaskExecutionResultPayload payload) {
        requireText(eventId, "eventId");
        requireText(eventType, "eventType");
        if (payload == null) throw new IllegalArgumentException("payload is required");
        requireText(payload.taskId(), "taskId");
        requireText(payload.attemptId(), "attemptId");
        if (payload.fencingToken() < 1) throw new IllegalArgumentException("fencingToken must be positive");
        String outcome = switch (eventType) {
            case "task.execution.succeeded" -> "SUCCEEDED";
            case "task.execution.failed" -> "FAILED";
            default -> throw new IllegalArgumentException("Unsupported execution result event type");
        };
        if ("SUCCEEDED".equals(outcome)) {
            requireText(payload.outputManifestRef(), "outputManifestRef");
            requireText(payload.resultDigest(), "resultDigest");
            if (!payload.resultDigest().matches("[0-9a-fA-F]{64}"))
                throw new IllegalArgumentException("resultDigest must be a SHA-256 hex digest");
        } else {
            requireText(payload.failureCategory(), "failureCategory");
            requireText(payload.safeErrorCode(), "safeErrorCode");
        }

        return transactionTemplate.execute(status -> {
            Integer alreadySeen = jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM task_execution_result_report WHERE event_id = ?", Integer.class, eventId);
            if (alreadySeen != null && alreadySeen > 0) return new ResultDecision("DUPLICATE", "EVENT_ALREADY_PROCESSED");
            TaskRow task = lockTask(payload.taskId());
            String disposition;
            String reason = null;
            if (!task.attemptId().equals(payload.attemptId()) || task.fencingToken() != payload.fencingToken()) {
                disposition = "STALE_ATTEMPT";
                reason = "FENCING_TOKEN_MISMATCH";
            } else if (!"RUNNING".equals(task.status())) {
                AcceptedRow accepted = findAccepted(payload.taskId());
                if (accepted != null && accepted.attemptId().equals(payload.attemptId())
                        && accepted.outcome().equals(outcome)
                        && java.util.Objects.equals(accepted.outputManifestRef(), payload.outputManifestRef())
                        && java.util.Objects.equals(accepted.resultDigest(), payload.resultDigest())
                        && java.util.Objects.equals(accepted.failureCategory(), payload.failureCategory())
                        && java.util.Objects.equals(accepted.safeErrorCode(), payload.safeErrorCode())) {
                    disposition = "DUPLICATE";
                    reason = "SAME_ATTEMPT_RESULT_ALREADY_ACCEPTED";
                } else if (accepted != null && accepted.attemptId().equals(payload.attemptId())) {
                    disposition = "CONFLICT";
                    reason = "ATTEMPT_RESULT_CONFLICT";
                } else {
                    disposition = "TASK_TERMINAL";
                    reason = "TASK_ALREADY_TERMINAL";
                }
            } else {
                jdbcTemplate.update("""
                        INSERT INTO task_accepted_execution_result (task_id, attempt_id, fencing_token, event_id,
                            outcome, output_manifest_ref, result_digest, failure_category, safe_error_code, accepted_at)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, UTC_TIMESTAMP(6))
                        """, payload.taskId(), payload.attemptId(), payload.fencingToken(), eventId, outcome,
                        payload.outputManifestRef(), payload.resultDigest(), payload.failureCategory(), payload.safeErrorCode());
                jdbcTemplate.update("UPDATE task_instance SET status = ?, updated_at = UTC_TIMESTAMP(6) WHERE task_id = ?",
                        outcome, payload.taskId());
                jdbcTemplate.update("""
                        UPDATE task_attempt SET status = ?, completed_at = UTC_TIMESTAMP(6)
                        WHERE task_id = ? AND attempt_id = ?
                        """, outcome, payload.taskId(), payload.attemptId());
                disposition = "ACCEPTED";
            }
            jdbcTemplate.update("""
                    INSERT INTO task_execution_result_report (event_id, task_id, attempt_id, fencing_token,
                        reported_outcome, disposition, reason_code, received_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?, UTC_TIMESTAMP(6))
                    """, eventId, payload.taskId(), payload.attemptId(), payload.fencingToken(),
                    outcome, disposition, reason);
            return new ResultDecision(disposition, reason);
        });
    }

    private static String id() { return UUID.randomUUID().toString().replace("-", ""); }
    private static void requireBoundedText(String value, String field, int maxLength) {
        requireText(value, field);
        if (value.codePointCount(0, value.length()) > maxLength) throw new IllegalArgumentException(field + " exceeds " + maxLength + " characters");
    }
    private static void requireText(String value, String field) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException(field + " is required");
    }

    private record TaskRow(String attemptId, long fencingToken, String status, String taskType) {}
    private record ContextSnapshot(String pipelineId, String pipelineVersion,
            List<TaskExecutionRequestedPayload.ImmutableReference> inputRefs,
            List<TaskExecutionRequestedPayload.ImmutableReference> resourceRefs, String correlationId) {}
    private record AcceptedRow(String attemptId, String outcome, String outputManifestRef, String resultDigest,
                               String failureCategory, String safeErrorCode) {}

    public record TaskCreationCommand(String taskType, String pipelineId, String pipelineVersion,
            List<TaskExecutionRequestedPayload.ImmutableReference> inputRefs,
            List<TaskExecutionRequestedPayload.ImmutableReference> resourceRefs, String correlationId) {}
    public record TaskAssignment(String taskId, String attemptId, long fencingToken, String status, String eventId) {}
    public record ResultDecision(String disposition, String reasonCode) {}
}
