package com.mtx.dataplatform.workerruntime.execution;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * <pre>
 * Worker 执行结果持久化服务
 * 用途：在 Worker Runtime 本地事务中保存执行结果事实和不可变 Outbox 事件。
 * 1. 相同 Task/Attempt/Fencing Token 的相同请求返回原 Event ID，保证提交幂等。
 * 2. 相同执行身份但结果内容不同视为冲突，不覆盖原始执行事实。
 * 3. 事务提交只保证本地结果与 Outbox 同时持久化，不代表 Kafka 已发送或 Task Control 已接受。
 * 4. Task/Attempt 状态权威性由 Task Control 决定。
 * </pre>
 */
@Service
public class ExecutionResultService {
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    private final ObjectMapper mapper;

    /**
     * <pre>
     * 构造 Worker 执行结果服务
     * 用途：注入结果持久化、事务管理和事件序列化依赖。
     * </pre>
     */
    public ExecutionResultService(JdbcTemplate jdbc, TransactionTemplate transactions, ObjectMapper mapper) {
        this.jdbc = jdbc;
        this.transactions = transactions;
        this.mapper = mapper;
    }

    /**
     * <pre>
     * 持久化一次执行结果及其事件。
     * 用途：校验请求并以 Task/Attempt 为唯一执行身份执行幂等提交；结果记录与事件 Outbox 必须在同一事务内写入。
     * 1. 校验任务身份、Fencing Token 和结果字段组合。
     * 2. 对相同执行身份执行幂等判定，冲突请求不得覆盖原结果。
     * 3. 结果记录和 Outbox 事件在同一事务中提交。
     * </pre>
     */
    public Submission submit(String taskId, String attemptId, ExecutionResultRequest request) {
        validate(taskId, attemptId, request);
        String outcome = request.outcome().toUpperCase();
        String requestHash = sha256(canonicalRequest(request, outcome));
        return transactions.execute(status -> {
            var existing = jdbc.query("""
                    SELECT request_sha256, event_id FROM worker_execution_result
                    WHERE task_id = ? AND attempt_id = ?
                    """, rs -> rs.next()
                    ? new Existing(rs.getString("request_sha256"), rs.getString("event_id")) : null,
                    taskId, attemptId);
            if (existing != null) {
                if (!existing.requestHash().equals(requestHash)) {
                    throw new ExecutionConflictException("EXECUTION_RESULT_CONFLICT");
                }
                return new Submission(existing.eventId(), "DUPLICATE", outcome);
            }

            String eventId = UUID.randomUUID().toString();
            Instant now = Instant.now();
            String eventType = "SUCCEEDED".equals(outcome)
                    ? "task.execution.succeeded" : "task.execution.failed";
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("taskId", taskId);
            payload.put("attemptId", attemptId);
            payload.put("fencingToken", request.fencingToken());
            if ("SUCCEEDED".equals(outcome)) {
                payload.put("outputManifestRef", request.outputManifestRef());
                payload.put("resultDigest", request.resultDigest());
            } else {
                payload.put("failureCategory", request.failureCategory());
                payload.put("safeErrorCode", request.safeErrorCode());
            }

            Map<String, Object> envelope = new LinkedHashMap<>();
            envelope.put("eventId", eventId);
            envelope.put("eventType", eventType);
            envelope.put("schemaVersion", 1);
            envelope.put("occurredAt", now.toString());
            envelope.put("createdAt", now.toString());
            envelope.put("producer", "worker-runtime");
            envelope.put("subject", "task/" + taskId);
            envelope.put("correlationId", request.correlationId() == null || request.correlationId().isBlank()
                    ? eventId : request.correlationId());
            if (request.causationId() != null && !request.causationId().isBlank()) {
                envelope.put("causationId", request.causationId());
            }
            envelope.put("payload", payload);

            final String eventJson;
            try {
                eventJson = mapper.writeValueAsString(envelope);
            } catch (JsonProcessingException exception) {
                throw new IllegalStateException("EVENT_SERIALIZATION_FAILED", exception);
            }

            jdbc.update("""
                    INSERT INTO worker_execution_result (
                        task_id, attempt_id, fencing_token, outcome, request_sha256, event_id, created_at
                    ) VALUES (?, ?, ?, ?, ?, ?, UTC_TIMESTAMP(6))
                    """, taskId, attemptId, request.fencingToken(), outcome, requestHash, eventId);
            jdbc.update("""
                    INSERT INTO worker_event_outbox (
                        event_id, event_type, task_id, event_payload, delivery_status,
                        attempt_count, next_attempt_at, created_at, updated_at
                    ) VALUES (?, ?, ?, ?, 'PENDING', 0, UTC_TIMESTAMP(6), UTC_TIMESTAMP(6), UTC_TIMESTAMP(6))
                    """, eventId, eventType, taskId, eventJson);
            return new Submission(eventId, "CREATED", outcome);
        });
    }

    /**
     * <pre>
     * 校验执行结果请求
     * 用途：检查执行身份、Fencing Token 和成功/失败结果字段组合。
     * </pre>
     */
    private static void validate(String taskId, String attemptId, ExecutionResultRequest request) {
        require(taskId, "taskId");
        require(attemptId, "attemptId");
        if (request == null || request.fencingToken() < 1) {
            throw new IllegalArgumentException("INVALID_FENCING_TOKEN");
        }
        require(request.outcome(), "outcome");
        String outcome = request.outcome().toUpperCase();
        if ("SUCCEEDED".equals(outcome)) {
            require(request.outputManifestRef(), "outputManifestRef");
            require(request.resultDigest(), "resultDigest");
            if (!request.resultDigest().matches("[0-9a-fA-F]{64}")) {
                throw new IllegalArgumentException("INVALID_RESULT_DIGEST");
            }
        } else if ("FAILED".equals(outcome)) {
            require(request.failureCategory(), "failureCategory");
            require(request.safeErrorCode(), "safeErrorCode");
            if (!request.failureCategory().matches("[A-Z][A-Z0-9_]{0,63}")
                    || !request.safeErrorCode().matches("[A-Z][A-Z0-9_.-]{0,127}")) {
                throw new IllegalArgumentException("INVALID_FAILURE_DIAGNOSTIC");
            }
        } else {
            throw new IllegalArgumentException("UNSUPPORTED_EXECUTION_OUTCOME");
        }
        if (request.correlationId() != null && !request.correlationId().isBlank()
                && !request.correlationId().matches("[A-Za-z0-9._:-]{1,128}")) {
            throw new IllegalArgumentException("INVALID_CORRELATION_ID");
        }
        if (request.causationId() != null && !request.causationId().isBlank()
                && request.causationId().length() > 128) {
            throw new IllegalArgumentException("INVALID_CAUSATION_ID");
        }
    }

    /**
     * <pre>
     * 生成执行结果规范化内容
     * 用途：以稳定字段顺序构造请求摘要输入，支持同一执行身份的内容幂等判定。
     * </pre>
     */
    private static String canonicalRequest(ExecutionResultRequest r, String outcome) {
        return String.join("\n", String.valueOf(r.fencingToken()), outcome,
                nullToEmpty(r.outputManifestRef()), nullToEmpty(r.resultDigest()),
                nullToEmpty(r.failureCategory()), nullToEmpty(r.safeErrorCode()),
                nullToEmpty(r.correlationId()), nullToEmpty(r.causationId()));
    }

    /**
     * <pre>
     * 计算执行请求 SHA-256 摘要
     * 用途：将规范化请求内容转换为固定长度摘要，用于相同执行身份的幂等比较。
     * </pre>
     */
    private static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception exception) {
            throw new IllegalStateException("SHA256_UNAVAILABLE", exception);
        }
    }

    private static String nullToEmpty(String value) { return value == null ? "" : value; }
    /**
     * <pre>
     * 校验执行请求必填文本
     * 用途：拒绝空白任务身份或结果字段，避免生成不完整的执行事实。
     * </pre>
     */
    private static void require(String value, String field) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException("INVALID_" + field.toUpperCase());
    }

    /**
     * <pre>
     * 已存在执行结果快照
     * 用途：承载幂等查询命中的请求摘要和原始 Event ID。
     * </pre>
     */
    private record Existing(String requestHash, String eventId) {}
    /**
     * <pre>
     * 执行结果提交响应
     * 用途：返回 Event ID、提交判定和执行结果类型，不表示 Kafka 或 Task Control 已确认。
     * </pre>
     */
    public record Submission(String eventId, String disposition, String outcome) {}

    /**
     * <pre>
     * 执行结果内容冲突异常
     * 用途：表示相同执行身份已绑定不同结果内容，拒绝覆盖原始执行事实。
     * </pre>
     */
    public static class ExecutionConflictException extends RuntimeException {
        /**
         * <pre>
         * 构造执行结果内容冲突异常
         * 用途：表示同一 Task/Attempt 已绑定不同结果内容，阻止覆盖已持久化的执行事实。
         * </pre>
         */
        public ExecutionConflictException(String message) { super(message); }
    }
}
