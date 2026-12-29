package com.mtx.dataplatform.workerruntime.execution;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.TaskExecutionRequestedPayload;
import com.mtx.dataplatform.contracts.TaskExecutionRequestedPayload.ImmutableReference;
import com.mtx.dataplatform.workerruntime.DisableWorkerRunner;
import com.mtx.dataplatform.workerruntime.execution.claim.WorkerExecutionClaimRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** 针对真实 MySQL 覆盖不可变 Registration 的加载，以及当前 Claim 的栅栏隔离（fencing）。 */
@ActiveProfiles("test")
@SpringBootTest(properties = {
        "spring.kafka.listener.auto-startup=false",
        "worker-runtime.outbox.publisher.enabled=false"
})
class ExecutionRegistrationSnapshotLoaderIntegrationTest implements DisableWorkerRunner {
    @Autowired private JdbcTemplate jdbc;
    @Autowired private ObjectMapper mapper;
    @Autowired private WorkerExecutionClaimRepository claims;
    @Autowired private ExecutionRegistrationSnapshotLoader loader;

    private final List<String> taskIds = new ArrayList<>();

    @AfterEach
    void cleanFixtures() {
        for (String taskId : taskIds) {
            jdbc.update("DELETE FROM worker_execution_work_item WHERE task_id = ?", taskId);
            jdbc.update("DELETE FROM worker_execution_registration WHERE task_id = ?", taskId);
        }
    }

    @Test
    void loadsTheOriginalPinnedExecutionContextForTheCurrentRunningClaim() {
        Fixture fixture = createRunningWork("snapshot-valid");

        var snapshot = loader.load(fixture.claim());

        assertThat(snapshot.registrationId()).isEqualTo(fixture.registrationId());
        assertThat(snapshot.eventId()).isEqualTo(fixture.eventId());
        assertThat(snapshot.registeredAt()).isNotNull();
        assertThat(snapshot.taskId()).isEqualTo(fixture.taskId());
        assertThat(snapshot.attemptId()).isEqualTo(fixture.attemptId());
        assertThat(snapshot.fencingToken()).isEqualTo(7L);
        assertThat(snapshot.taskType()).isEqualTo("PIPELINE_EXECUTION");
        assertThat(snapshot.pipelineId()).isEqualTo("orders-hourly");
        assertThat(snapshot.pipelineVersion()).isEqualTo("v17");
        assertThat(snapshot.inputRefs()).containsExactly(
                new ImmutableReference("ingestion-record/record-001", "sha256:" + "a".repeat(64)));
        assertThat(snapshot.resourceRefs()).containsExactly(
                new ImmutableReference("dictionary/city", "sha256:" + "b".repeat(64)));
    }

    @Test
    void returnsDefensivelyImmutableReferenceLists() {
        Fixture fixture = createRunningWork("snapshot-immutable");
        var snapshot = loader.load(fixture.claim());

        assertThatThrownBy(() -> snapshot.inputRefs().add(
                new ImmutableReference("other", "v1")))
                .isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> snapshot.resourceRefs().clear())
                .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void rejectsClaimsWithMismatchedTokenGenerationRunnerOrGlobalFencingToken() {
        Fixture fixture = createRunningWork("snapshot-stale");

        var staleToken = new WorkerExecutionClaimRepository.Claim(
                fixture.claim().workItemId(), fixture.taskId(), fixture.attemptId(), 7L,
                fixture.claim().claimGeneration(), UUID.randomUUID().toString(),
                fixture.claim().runnerId(), fixture.claim().leaseUntil());
        var staleGeneration = new WorkerExecutionClaimRepository.Claim(
                fixture.claim().workItemId(), fixture.taskId(), fixture.attemptId(), 7L,
                fixture.claim().claimGeneration() + 1, fixture.claim().claimToken(),
                fixture.claim().runnerId(), fixture.claim().leaseUntil());
        var staleRunner = new WorkerExecutionClaimRepository.Claim(
                fixture.claim().workItemId(), fixture.taskId(), fixture.attemptId(), 7L,
                fixture.claim().claimGeneration(), fixture.claim().claimToken(),
                "another-runner", fixture.claim().leaseUntil());
        var staleFencing = new WorkerExecutionClaimRepository.Claim(
                fixture.claim().workItemId(), fixture.taskId(), fixture.attemptId(), 8L,
                fixture.claim().claimGeneration(), fixture.claim().claimToken(),
                fixture.claim().runnerId(), fixture.claim().leaseUntil());

        for (var stale : List.of(staleToken, staleGeneration, staleRunner, staleFencing)) {
            assertThatThrownBy(() -> loader.load(stale))
                    .isInstanceOf(WorkerExecutionClaimRepository.ClaimFencedException.class)
                    .hasMessage("WORKER_EXECUTION_CLAIM_FENCED");
        }
    }

    @Test
    void rejectsExpiredClaimAndWorkItemThatHasNotStarted() {
        Fixture fixture = createClaimedWork("snapshot-not-running");

        assertThatThrownBy(() -> loader.load(fixture.claim()))
                .isInstanceOf(WorkerExecutionClaimRepository.ClaimFencedException.class);

        claims.markRunning(fixture.claim());
        jdbc.update("""
                UPDATE worker_execution_work_item
                SET lease_until = TIMESTAMP('1900-01-01 00:00:00')
                WHERE work_item_id = ?
                """, fixture.workItemId());

        assertThatThrownBy(() -> loader.load(fixture.claim()))
                .isInstanceOf(WorkerExecutionClaimRepository.ClaimFencedException.class);
    }

    @Test
    void fencesThePreviousGenerationAfterRunningWorkIsTakenOver() {
        Fixture fixture = createRunningWork("snapshot-takeover");
        jdbc.update("""
                UPDATE worker_execution_work_item
                SET lease_until = TIMESTAMP('1900-01-01 00:00:00')
                WHERE work_item_id = ?
                """, fixture.workItemId());

        var replacement = claims.claimNext("runner-snapshot-replacement", Duration.ofMinutes(5));
        assertThat(replacement).isNotNull();
        assertThat(replacement.workItemId()).isEqualTo(fixture.workItemId());
        assertThat(replacement.claimGeneration()).isEqualTo(fixture.claim().claimGeneration() + 1);

        assertThatThrownBy(() -> loader.load(fixture.claim()))
                .isInstanceOf(WorkerExecutionClaimRepository.ClaimFencedException.class);
        claims.markRunning(replacement);
        var currentSnapshot = loader.load(replacement);
        assertThat(currentSnapshot.taskId()).isEqualTo(fixture.taskId());
        assertThat(currentSnapshot.pipelineVersion()).isEqualTo("v17");
    }

    @Test
    void rejectsLatestPipelineVersionEvenWhenRegistrationColumnsMatch() throws Exception {
        Fixture fixture = createRunningWork("snapshot-latest-version");
        TaskExecutionRequestedPayload latest = new TaskExecutionRequestedPayload(
                fixture.taskId(), fixture.attemptId(), 7L, "PIPELINE_EXECUTION",
                "orders-hourly", "latest",
                List.of(new ImmutableReference(
                        "ingestion-record/record-001", "sha256:" + "a".repeat(64))),
                List.of(new ImmutableReference(
                        "dictionary/city", "sha256:" + "b".repeat(64))));
        jdbc.update("""
                UPDATE worker_execution_registration
                SET pipeline_version = 'latest', execution_context = ?
                WHERE registration_id = ?
                """, mapper.writeValueAsString(latest), fixture.registrationId());

        assertThatThrownBy(() -> loader.load(fixture.claim()))
                .isInstanceOf(ExecutionRegistrationSnapshotLoader.InvalidExecutionSnapshotException.class)
                .hasMessage("EXECUTION_CONTEXT_SNAPSHOT_INVALID");
    }

    @Test
    void rejectsRegistrationColumnsThatDisagreeWithTheSerializedSnapshot() {
        Fixture fixture = createRunningWork("snapshot-column-mismatch");
        jdbc.update("""
                UPDATE worker_execution_registration
                SET pipeline_version = 'v18'
                WHERE registration_id = ?
                """, fixture.registrationId());

        assertThatThrownBy(() -> loader.load(fixture.claim()))
                .isInstanceOf(ExecutionRegistrationSnapshotLoader.InvalidExecutionSnapshotException.class)
                .hasMessage("EXECUTION_CONTEXT_SNAPSHOT_INVALID");
    }

    @Test
    void rejectsStructurallyIncompleteOrUnpinnedExecutionContext() {
        Fixture fixture = createRunningWork("snapshot-invalid-json-shape");
        jdbc.update("""
                UPDATE worker_execution_registration
                SET execution_context = JSON_OBJECT()
                WHERE registration_id = ?
                """, fixture.registrationId());

        assertThatThrownBy(() -> loader.load(fixture.claim()))
                .isInstanceOf(ExecutionRegistrationSnapshotLoader.InvalidExecutionSnapshotException.class)
                .hasMessage("EXECUTION_CONTEXT_SNAPSHOT_INVALID");
    }

    private Fixture createRunningWork(String prefix) {
        Fixture fixture = createClaimedWork(prefix);
        claims.markRunning(fixture.claim());
        return fixture;
    }

    private Fixture createClaimedWork(String prefix) {
        String suffix = UUID.randomUUID().toString().replace("-", "");
        String taskId = prefix + "-" + suffix;
        String attemptId = "attempt-" + suffix;
        String eventId = UUID.randomUUID().toString();
        taskIds.add(taskId);

        TaskExecutionRequestedPayload payload = new TaskExecutionRequestedPayload(
                taskId,
                attemptId,
                7L,
                "PIPELINE_EXECUTION",
                "orders-hourly",
                "v17",
                List.of(new ImmutableReference(
                        "ingestion-record/record-001", "sha256:" + "a".repeat(64))),
                List.of(new ImmutableReference(
                        "dictionary/city", "sha256:" + "b".repeat(64))));
        final String executionContext;
        try {
            executionContext = mapper.writeValueAsString(payload);
        } catch (Exception exception) {
            throw new IllegalStateException("TEST_EXECUTION_CONTEXT_SERIALIZATION_FAILED", exception);
        }

        jdbc.update("""
                INSERT INTO worker_execution_registration
                    (task_id, attempt_id, event_id, fencing_token, pipeline_id, pipeline_version,
                     execution_context, registration_status, registered_at)
                VALUES (?, ?, ?, 7, 'orders-hourly', 'v17', ?, 'REGISTERED', UTC_TIMESTAMP(6))
                """, taskId, attemptId, eventId, executionContext);
        Long registrationId = jdbc.queryForObject("""
                SELECT registration_id FROM worker_execution_registration
                WHERE task_id = ? AND attempt_id = ?
                """, Long.class, taskId, attemptId);
        jdbc.update("""
                INSERT INTO worker_execution_work_item
                    (task_id, attempt_id, registration_id, work_status, available_at,
                     claim_generation, created_at, updated_at)
                VALUES (?, ?, ?, 'READY', TIMESTAMP('1900-01-01 00:00:00'), 0,
                        UTC_TIMESTAMP(6), UTC_TIMESTAMP(6))
                """, taskId, attemptId, registrationId);

        var claim = claims.claimNext("runner-snapshot", Duration.ofMinutes(5));
        if (claim == null || !taskId.equals(claim.taskId())) {
            throw new IllegalStateException("TEST_WORK_ITEM_NOT_CLAIMED");
        }
        return new Fixture(taskId, attemptId, eventId, registrationId, claim.workItemId(), claim);
    }

    private record Fixture(
            String taskId,
            String attemptId,
            String eventId,
            long registrationId,
            long workItemId,
            WorkerExecutionClaimRepository.Claim claim) {}
}
