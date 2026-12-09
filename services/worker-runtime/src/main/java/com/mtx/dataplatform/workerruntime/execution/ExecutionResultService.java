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
 * Records a simulated execution result and its immutable event in one local transaction.
 * Task Control remains responsible for checking attempt identity and accepting/rejecting it.
 */
@Service
public class ExecutionResultService {
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    private final ObjectMapper mapper;

    public ExecutionResultService(JdbcTemplate jdbc, TransactionTemplate transactions, ObjectMapper mapper) {
        this.jdbc = jdbc;
        this.transactions = transactions;
        this.mapper = mapper;
    }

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

    private static String canonicalRequest(ExecutionResultRequest r, String outcome) {
        return String.join("\n", String.valueOf(r.fencingToken()), outcome,
                nullToEmpty(r.outputManifestRef()), nullToEmpty(r.resultDigest()),
                nullToEmpty(r.failureCategory()), nullToEmpty(r.safeErrorCode()),
                nullToEmpty(r.correlationId()), nullToEmpty(r.causationId()));
    }

    private static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception exception) {
            throw new IllegalStateException("SHA256_UNAVAILABLE", exception);
        }
    }

    private static String nullToEmpty(String value) { return value == null ? "" : value; }
    private static void require(String value, String field) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException("INVALID_" + field.toUpperCase());
    }

    private record Existing(String requestHash, String eventId) {}
    public record Submission(String eventId, String disposition, String outcome) {}

    public static class ExecutionConflictException extends RuntimeException {
        public ExecutionConflictException(String message) { super(message); }
    }
}
