package com.mtx.dataplatform.workerruntime.execution;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.workerruntime.execution.claim.WorkerExecutionClaimRepository;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * Claim-aware result commit boundary.
 *
 * <p>Physical output persistence is deliberately outside MySQL transactions:
 * a short preflight transaction fences the current Claim, the Writer persists an
 * immutable generation-scoped artifact, and a second short transaction fences the
 * Claim again while committing Result, Outbox, and RESULT_REPORTED atomically.</p>
 *
 * <p>If the Claim is lost while writing, the artifact may remain as an isolated
 * orphan under its Claim Generation, but no execution result or event is committed.</p>
 */
@Service
public class ClaimAwareExecutionResultService {
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;
    private final ObjectMapper mapper;
    private final WorkerOutputWriter outputWriter;

    public ClaimAwareExecutionResultService(
            JdbcTemplate jdbc,
            TransactionTemplate transactions,
            ObjectMapper mapper,
            @Qualifier("claimAwareWorkerOutputWriter") WorkerOutputWriter outputWriter
    ) {
        this.jdbc = jdbc;
        this.transactions = transactions;
        this.mapper = mapper;
        this.outputWriter = outputWriter;
    }

    /**
     * Persist an immutable artifact outside the control transaction, then commit its
     * result only if the same unexpired Claim is still current.
     */
    public ExecutionResultService.Submission submit(
            WorkerExecutionClaimRepository.Claim claim,
            ExecutionResultRequest request
    ) {
        validate(claim, request);
        String outcome = request.outcome().toUpperCase();
        String requestHash = sha256(canonicalRequest(claim, request, outcome));

        // The first transaction is intentionally read/lock-only. It releases the
        // Work Item row before any local filesystem or remote storage operation.
        Preflight preflight = Objects.requireNonNull(
                transactions.execute(status -> preflight(claim, requestHash)),
                "Claim preflight transaction returned no result"
        );

        WorkerOutputWriter.OutputArtifact artifact = "SUCCEEDED".equals(outcome)
                ? outputWriter.persistForClaim(
                        claim.taskId(), claim.attemptId(), claim.fencingToken(),
                        claim.claimGeneration(), request.outputContent())
                : null;

        if (preflight.duplicate()) {
            return submission(preflight.eventId(), "DUPLICATE", outcome, artifact);
        }

        // The second transaction re-reads and re-fences the Claim. A lease expiry,
        // reassignment, or conflicting concurrent submission during the physical
        // write therefore cannot become an accepted execution result.
        return Objects.requireNonNull(
                transactions.execute(status -> commit(claim, request, requestHash, outcome, artifact)),
                "Claim-aware result commit transaction returned no result"
        );
    }

    private Preflight preflight(
            WorkerExecutionClaimRepository.Claim claim,
            String requestHash
    ) {
        WorkItem work = loadWorkItemForUpdate(claim);
        if (work == null) {
            throw fenced();
        }

        Existing existing = findExisting(claim);
        if ("RESULT_REPORTED".equals(work.status())) {
            if (isExactDuplicate(work, existing, requestHash)) {
                return new Preflight(true, existing.eventId());
            }
            throw new ExecutionResultService.ExecutionConflictException("EXECUTION_RESULT_CONFLICT");
        }
        if (existing != null) {
            throw new IllegalStateException("WORKER_RESULT_WORK_ITEM_STATE_INCONSISTENT");
        }
        if (!isCurrentClaim(work, claim)) {
            throw fenced();
        }
        return new Preflight(false, null);
    }

    private ExecutionResultService.Submission commit(
            WorkerExecutionClaimRepository.Claim claim,
            ExecutionResultRequest request,
            String requestHash,
            String outcome,
            WorkerOutputWriter.OutputArtifact artifact
    ) {
        WorkItem work = loadWorkItemForUpdate(claim);
        if (work == null) {
            throw fenced();
        }

        Existing existing = findExisting(claim);
        // Two concurrent exact submissions may both pass preflight and persist the
        // same immutable artifact. The first commits; the second observes that exact
        // committed fact and returns DUPLICATE without creating another Outbox event.
        if ("RESULT_REPORTED".equals(work.status())) {
            if (isExactDuplicate(work, existing, requestHash)) {
                return submission(existing.eventId(), "DUPLICATE", outcome, artifact);
            }
            throw new ExecutionResultService.ExecutionConflictException("EXECUTION_RESULT_CONFLICT");
        }
        if (existing != null) {
            throw new IllegalStateException("WORKER_RESULT_WORK_ITEM_STATE_INCONSISTENT");
        }
        if (!isCurrentClaim(work, claim)) {
            throw fenced();
        }
        if ("SUCCEEDED".equals(outcome) && artifact == null) {
            throw new IllegalStateException("WORKER_OUTPUT_ARTIFACT_MISSING");
        }

        String eventId = UUID.randomUUID().toString();
        Instant now = Instant.now();
        String eventType = "SUCCEEDED".equals(outcome)
                ? "task.execution.succeeded" : "task.execution.failed";
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("taskId", claim.taskId());
        payload.put("attemptId", claim.attemptId());
        payload.put("fencingToken", claim.fencingToken());
        if ("SUCCEEDED".equals(outcome)) {
            payload.put("outputManifestRef", artifact.outputManifestRef());
            payload.put("resultDigest", artifact.resultDigest());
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
        envelope.put("subject", "task/" + claim.taskId());
        envelope.put("correlationId", request.correlationId() == null
                || request.correlationId().isBlank() ? eventId : request.correlationId());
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
                    task_id, attempt_id, fencing_token, claim_generation, runner_id,
                    outcome, request_sha256, event_id, created_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, UTC_TIMESTAMP(6))
                """, claim.taskId(), claim.attemptId(), claim.fencingToken(),
                claim.claimGeneration(), claim.runnerId(), outcome, requestHash, eventId);
        jdbc.update("""
                INSERT INTO worker_event_outbox (
                    event_id, event_type, task_id, event_payload, delivery_status,
                    attempt_count, next_attempt_at, created_at, updated_at
                ) VALUES (?, ?, ?, ?, 'PENDING', 0, UTC_TIMESTAMP(6),
                          UTC_TIMESTAMP(6), UTC_TIMESTAMP(6))
                """, eventId, eventType, claim.taskId(), eventJson);

        int changed = jdbc.update("""
                UPDATE worker_execution_work_item
                SET work_status = 'RESULT_REPORTED',
                    result_event_id = ?,
                    result_reported_at = UTC_TIMESTAMP(6),
                    claim_token = NULL,
                    lease_until = NULL,
                    updated_at = UTC_TIMESTAMP(6)
                WHERE work_item_id = ?
                  AND task_id = ?
                  AND attempt_id = ?
                  AND work_status = 'RUNNING'
                  AND claim_generation = ?
                  AND claim_token = ?
                  AND runner_id = ?
                  AND lease_until > UTC_TIMESTAMP(6)
                """, eventId, claim.workItemId(), claim.taskId(), claim.attemptId(),
                claim.claimGeneration(), claim.claimToken(), claim.runnerId());
        if (changed != 1) {
            throw fenced();
        }
        return submission(eventId, "CREATED", outcome, artifact);
    }

    private WorkItem loadWorkItemForUpdate(WorkerExecutionClaimRepository.Claim claim) {
        return jdbc.query("""
                SELECT w.work_status, w.claim_generation, w.claim_token, w.runner_id,
                       w.result_event_id, (w.lease_until > UTC_TIMESTAMP(6)) AS lease_valid,
                       r.fencing_token
                FROM worker_execution_work_item w
                JOIN worker_execution_registration r
                  ON r.registration_id = w.registration_id
                WHERE w.work_item_id = ?
                  AND w.task_id = ?
                  AND w.attempt_id = ?
                FOR UPDATE
                """, rs -> rs.next() ? new WorkItem(
                        rs.getString("work_status"),
                        rs.getLong("claim_generation"),
                        rs.getString("claim_token"),
                        rs.getString("runner_id"),
                        rs.getString("result_event_id"),
                        rs.getBoolean("lease_valid"),
                        rs.getLong("fencing_token")) : null,
                claim.workItemId(), claim.taskId(), claim.attemptId());
    }

    private Existing findExisting(WorkerExecutionClaimRepository.Claim claim) {
        return jdbc.query("""
                SELECT request_sha256, event_id
                FROM worker_execution_result
                WHERE task_id = ? AND attempt_id = ?
                """, rs -> rs.next()
                ? new Existing(rs.getString("request_sha256"), rs.getString("event_id")) : null,
                claim.taskId(), claim.attemptId());
    }

    private static boolean isExactDuplicate(WorkItem work, Existing existing, String requestHash) {
        return existing != null
                && existing.requestHash().equals(requestHash)
                && existing.eventId().equals(work.resultEventId());
    }

    private static boolean isCurrentClaim(
            WorkItem work,
            WorkerExecutionClaimRepository.Claim claim
    ) {
        return "RUNNING".equals(work.status())
                && work.claimGeneration() == claim.claimGeneration()
                && claim.fencingToken() == work.fencingToken()
                && claim.claimToken().equals(work.claimToken())
                && claim.runnerId().equals(work.runnerId())
                && work.leaseValid();
    }

    private static WorkerExecutionClaimRepository.ClaimFencedException fenced() {
        return new WorkerExecutionClaimRepository.ClaimFencedException("WORKER_EXECUTION_CLAIM_FENCED");
    }

    private static void validate(
            WorkerExecutionClaimRepository.Claim claim,
            ExecutionResultRequest request
    ) {
        if (claim == null || claim.claimToken() == null || claim.claimToken().isBlank()
                || claim.runnerId() == null || claim.runnerId().isBlank()
                || claim.claimGeneration() < 1 || claim.fencingToken() < 1) {
            throw new IllegalArgumentException("INVALID_WORKER_CLAIM");
        }
        if (request == null || request.fencingToken() != claim.fencingToken()
                || request.outcome() == null) {
            throw new IllegalArgumentException("INVALID_EXECUTION_RESULT");
        }
        if (request.correlationId() != null && !request.correlationId().isBlank()
                && !request.correlationId().matches("[A-Za-z0-9._:-]{1,128}")) {
            throw new IllegalArgumentException("INVALID_CORRELATION_ID");
        }
        if (request.causationId() != null && !request.causationId().isBlank()
                && request.causationId().length() > 128) {
            throw new IllegalArgumentException("INVALID_CAUSATION_ID");
        }

        String outcome = request.outcome().toUpperCase();
        if ("SUCCEEDED".equals(outcome)) {
            if (request.outputContent() == null || request.outputContent().isBlank()
                    || request.failureCategory() != null || request.safeErrorCode() != null
                    || request.outputContent().getBytes(StandardCharsets.UTF_8).length > 10 * 1024 * 1024) {
                throw new IllegalArgumentException("INVALID_SUCCESS_RESULT");
            }
        } else if ("FAILED".equals(outcome)) {
            if (request.outputContent() != null || request.failureCategory() == null
                    || !request.failureCategory().matches("[A-Z][A-Z0-9_]{0,63}")
                    || request.safeErrorCode() == null
                    || !request.safeErrorCode().matches("[A-Z][A-Z0-9_.-]{0,127}")) {
                throw new IllegalArgumentException("INVALID_FAILURE_RESULT");
            }
        } else {
            throw new IllegalArgumentException("UNSUPPORTED_EXECUTION_OUTCOME");
        }
    }

    private static String canonicalRequest(
            WorkerExecutionClaimRepository.Claim claim,
            ExecutionResultRequest request,
            String outcome
    ) {
        return String.join("\n", claim.taskId(), claim.attemptId(),
                Long.toString(claim.fencingToken()), Long.toString(claim.claimGeneration()),
                claim.runnerId(), outcome, nullToEmpty(request.outputContent()),
                nullToEmpty(request.failureCategory()), nullToEmpty(request.safeErrorCode()),
                nullToEmpty(request.correlationId()), nullToEmpty(request.causationId()));
    }

    private static String nullToEmpty(String value) {
        return value == null ? "" : value;
    }

    private static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception exception) {
            throw new IllegalStateException("SHA256_UNAVAILABLE", exception);
        }
    }

    private static ExecutionResultService.Submission submission(
            String eventId,
            String disposition,
            String outcome,
            WorkerOutputWriter.OutputArtifact artifact
    ) {
        return new ExecutionResultService.Submission(
                eventId, disposition, outcome,
                artifact == null ? null : artifact.outputManifestRef(),
                artifact == null ? null : artifact.resultDigest(),
                artifact == null ? null : artifact.manifestDigest()
        );
    }

    private record Preflight(boolean duplicate, String eventId) { }
    private record WorkItem(
            String status, long claimGeneration, String claimToken,
            String runnerId, String resultEventId, boolean leaseValid,
            long fencingToken
    ) { }
    private record Existing(String requestHash, String eventId) { }
}
