package com.mtx.dataplatform.workerruntime.execution;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.TaskExecutionRequestedPayload;
import com.mtx.dataplatform.contracts.TaskExecutionRequestedPayload.ImmutableReference;
import com.mtx.dataplatform.workerruntime.execution.claim.WorkerExecutionClaimRepository;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.List;

/**
 * Loads the immutable execution authorization captured at Kafka registration time.
 *
 * The Work Item remains the authority for the current local Claim. Registration columns
 * are checked against the serialized contract snapshot so a partial or corrupted
 * authorization record cannot be passed to an Executor as a valid execution context.
 */
@Component
public class ExecutionRegistrationSnapshotLoader {
    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;

    public ExecutionRegistrationSnapshotLoader(JdbcTemplate jdbc, ObjectMapper mapper) {
        this.jdbc = jdbc;
        this.mapper = mapper;
    }

    /**
     * Returns a defensive, immutable snapshot only for the current unexpired RUNNING Claim.
     * This is a single read; it does not reserve the Claim or replace final commit fencing.
     */
    public ExecutionSnapshot load(WorkerExecutionClaimRepository.Claim claim) {
        validateClaim(claim);

        RegistrationRow row = jdbc.query("""
                SELECT w.work_status, w.claim_generation, w.claim_token, w.runner_id,
                       (w.lease_until > UTC_TIMESTAMP(6)) AS lease_valid,
                       r.registration_id, r.task_id AS registration_task_id,
                       r.attempt_id AS registration_attempt_id, r.event_id,
                       r.fencing_token, r.pipeline_id, r.pipeline_version,
                       CAST(r.execution_context AS CHAR) AS execution_context,
                       r.registration_status, r.registered_at
                FROM worker_execution_work_item w
                JOIN worker_execution_registration r
                  ON r.registration_id = w.registration_id
                WHERE w.work_item_id = ?
                  AND w.task_id = ?
                  AND w.attempt_id = ?
                """, rs -> rs.next() ? new RegistrationRow(
                rs.getString("work_status"),
                rs.getLong("claim_generation"),
                rs.getString("claim_token"),
                rs.getString("runner_id"),
                rs.getBoolean("lease_valid"),
                rs.getLong("registration_id"),
                rs.getString("registration_task_id"),
                rs.getString("registration_attempt_id"),
                rs.getString("event_id"),
                rs.getLong("fencing_token"),
                rs.getString("pipeline_id"),
                rs.getString("pipeline_version"),
                rs.getString("execution_context"),
                rs.getString("registration_status"),
                rs.getTimestamp("registered_at").toInstant()) : null,
                claim.workItemId(), claim.taskId(), claim.attemptId());

        if (row == null || !"RUNNING".equals(row.workStatus())
                || row.claimGeneration() != claim.claimGeneration()
                || !claim.claimToken().equals(row.claimToken())
                || !claim.runnerId().equals(row.runnerId())
                || claim.fencingToken() != row.fencingToken()
                || !row.leaseValid()) {
            throw new WorkerExecutionClaimRepository.ClaimFencedException(
                    "WORKER_EXECUTION_CLAIM_FENCED");
        }

        if (!"REGISTERED".equals(row.registrationStatus())
                || !claim.taskId().equals(row.registrationTaskId())
                || !claim.attemptId().equals(row.registrationAttemptId())
                || row.eventId() == null || row.eventId().isBlank()
                || row.pipelineId() == null || row.pipelineId().isBlank()
                || row.pipelineVersion() == null || row.pipelineVersion().isBlank()) {
            throw new InvalidExecutionSnapshotException("EXECUTION_REGISTRATION_IDENTITY_INVALID");
        }

        final TaskExecutionRequestedPayload payload;
        try {
            payload = mapper.readValue(row.executionContext(), TaskExecutionRequestedPayload.class);
        } catch (JsonProcessingException | IllegalArgumentException exception) {
            throw new InvalidExecutionSnapshotException(
                    "EXECUTION_CONTEXT_SNAPSHOT_INVALID", exception);
        }

        validatePayload(row, payload);
        return new ExecutionSnapshot(
                row.registrationId(),
                row.eventId(),
                row.registeredAt(),
                payload.taskId(),
                payload.attemptId(),
                payload.fencingToken(),
                payload.taskType(),
                payload.pipelineId(),
                payload.pipelineVersion(),
                List.copyOf(payload.inputRefs()),
                List.copyOf(payload.resourceRefs()));
    }

    private static void validateClaim(WorkerExecutionClaimRepository.Claim claim) {
        if (claim == null || claim.workItemId() < 1 || blank(claim.taskId())
                || blank(claim.attemptId()) || claim.fencingToken() < 1
                || claim.claimGeneration() < 1 || blank(claim.claimToken())
                || blank(claim.runnerId())) {
            throw new IllegalArgumentException("INVALID_WORKER_CLAIM");
        }
    }

    private static void validatePayload(RegistrationRow row, TaskExecutionRequestedPayload payload) {
        if (payload == null
                || !row.registrationTaskId().equals(payload.taskId())
                || !row.registrationAttemptId().equals(payload.attemptId())
                || row.fencingToken() != payload.fencingToken()
                || !row.pipelineId().equals(payload.pipelineId())
                || !row.pipelineVersion().equals(payload.pipelineVersion())
                || blank(payload.taskType()) || payload.taskType().length() > 64
                || payload.pipelineId().length() > 128
                || payload.pipelineVersion().length() > 128
                || "latest".equalsIgnoreCase(payload.pipelineVersion())
                || payload.inputRefs() == null || payload.inputRefs().isEmpty()
                || payload.resourceRefs() == null
                || invalidReferences(payload.inputRefs())
                || invalidReferences(payload.resourceRefs())) {
            throw new InvalidExecutionSnapshotException("EXECUTION_CONTEXT_SNAPSHOT_INVALID");
        }
    }

    private static boolean invalidReferences(List<ImmutableReference> references) {
        return references.stream().anyMatch(reference -> reference == null
                || blank(reference.ref()) || reference.ref().length() > 1024
                || blank(reference.version()) || reference.version().length() > 128
                || "latest".equalsIgnoreCase(reference.version()));
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }

    private record RegistrationRow(
            String workStatus,
            long claimGeneration,
            String claimToken,
            String runnerId,
            boolean leaseValid,
            long registrationId,
            String registrationTaskId,
            String registrationAttemptId,
            String eventId,
            long fencingToken,
            String pipelineId,
            String pipelineVersion,
            String executionContext,
            String registrationStatus,
            Instant registeredAt) {}

    /** Immutable typed view of the original execution authorization. */
    public record ExecutionSnapshot(
            long registrationId,
            String eventId,
            Instant registeredAt,
            String taskId,
            String attemptId,
            long fencingToken,
            String taskType,
            String pipelineId,
            String pipelineVersion,
            List<ImmutableReference> inputRefs,
            List<ImmutableReference> resourceRefs) {}

    public static class InvalidExecutionSnapshotException extends RuntimeException {
        public InvalidExecutionSnapshotException(String message) {
            super(message);
        }

        public InvalidExecutionSnapshotException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
