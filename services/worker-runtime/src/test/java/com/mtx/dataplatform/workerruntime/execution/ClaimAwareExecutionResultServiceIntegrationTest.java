package com.mtx.dataplatform.workerruntime.execution;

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

/** Real MySQL tests for Claim fencing and the atomic result/outbox/work-item commit. */
@ActiveProfiles("test")
@SpringBootTest(properties = {
        "spring.kafka.listener.auto-startup=false",
        "worker-runtime.outbox.publisher.enabled=false"
})
class ClaimAwareExecutionResultServiceIntegrationTest {
    @Autowired private JdbcTemplate jdbc;
    @Autowired private WorkerExecutionClaimRepository claims;
    @Autowired private ClaimAwareExecutionResultService results;

    private final List<String> taskIds = new ArrayList<>();

    @AfterEach
    void cleanFixtures() {
        for (String taskId : taskIds) {
            jdbc.update("DELETE FROM worker_event_outbox WHERE task_id = ?", taskId);
            jdbc.update("DELETE FROM worker_execution_result WHERE task_id = ?", taskId);
            jdbc.update("DELETE FROM worker_execution_work_item WHERE task_id = ?", taskId);
            jdbc.update("DELETE FROM worker_execution_registration WHERE task_id = ?", taskId);
        }
    }

    @Test
    void commitsResultOutboxAndReportedStateTogetherAndSupportsExactRetry() {
        Fixture fixture = createRunningWork("claim-result-success");
        var request = new ExecutionResultRequest(7, "SUCCEEDED", "{\"rows\":[1,2]}",
                null, null, "correlation-1", "cause-1");

        var first = results.submit(fixture.claim(), request);
        assertThat(first.disposition()).isEqualTo("CREATED");
        assertThat(first.outputManifestRef())
                .contains("/" + fixture.claim().claimGeneration() + "/manifest.json");
        assertThat(status(fixture.taskId())).isEqualTo("RESULT_REPORTED");
        assertThat(jdbc.queryForObject("""
                SELECT claim_token IS NULL AND lease_until IS NULL
                FROM worker_execution_work_item WHERE task_id = ?
                """, Boolean.class, fixture.taskId())).isTrue();
        assertThat(jdbc.queryForObject("""
                SELECT claim_generation = ? AND runner_id = 'runner-result'
                FROM worker_execution_result WHERE task_id = ?
                """, Boolean.class, fixture.claim().claimGeneration(), fixture.taskId())).isTrue();
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM worker_event_outbox WHERE task_id = ?
                """, Integer.class, fixture.taskId())).isEqualTo(1);

        String eventPayload = jdbc.queryForObject("""
                SELECT event_payload FROM worker_event_outbox WHERE task_id = ?
                """, String.class, fixture.taskId());
        assertThat(eventPayload).contains(first.outputManifestRef());
        assertThat(eventPayload).doesNotContain(fixture.claim().claimToken());

        var retry = results.submit(fixture.claim(), request);
        assertThat(retry.disposition()).isEqualTo("DUPLICATE");
        assertThat(retry.eventId()).isEqualTo(first.eventId());
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM worker_event_outbox WHERE task_id = ?
                """, Integer.class, fixture.taskId())).isEqualTo(1);

        assertThatThrownBy(() -> results.submit(fixture.claim(),
                new ExecutionResultRequest(7, "SUCCEEDED", "{\"rows\":[9]}",
                        null, null, "correlation-1", "cause-1")))
                .isInstanceOf(ExecutionResultService.ExecutionConflictException.class)
                .hasMessage("EXECUTION_RESULT_CONFLICT");
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM worker_event_outbox WHERE task_id = ?
                """, Integer.class, fixture.taskId())).isEqualTo(1);
    }

    @Test
    void rejectsAStaleClaimWithoutWritingResultOrOutbox() {
        Fixture fixture = createRunningWork("claim-result-stale");
        var stale = new WorkerExecutionClaimRepository.Claim(
                fixture.claim().workItemId(), fixture.claim().taskId(), fixture.claim().attemptId(),
                fixture.claim().fencingToken(), fixture.claim().claimGeneration(),
                UUID.randomUUID().toString(), fixture.claim().runnerId(), fixture.claim().leaseUntil());

        assertThatThrownBy(() -> results.submit(stale,
                new ExecutionResultRequest(7, "SUCCEEDED", "{\"ok\":true}",
                        null, null, null, null)))
                .isInstanceOf(WorkerExecutionClaimRepository.ClaimFencedException.class)
                .hasMessage("WORKER_EXECUTION_CLAIM_FENCED");
        assertThat(status(fixture.taskId())).isEqualTo("RUNNING");
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM worker_execution_result WHERE task_id = ?
                """, Integer.class, fixture.taskId())).isZero();
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM worker_event_outbox WHERE task_id = ?
                """, Integer.class, fixture.taskId())).isZero();
    }

    @Test
    void rejectsExpiredClaimWithoutCreatingExecutionFacts() {
        Fixture fixture = createRunningWork("claim-result-expired");
        jdbc.update("""
                UPDATE worker_execution_work_item
                SET lease_until = TIMESTAMP('2000-01-01 00:00:00')
                WHERE task_id = ?
                """, fixture.taskId());

        assertThatThrownBy(() -> results.submit(fixture.claim(),
                new ExecutionResultRequest(7, "FAILED", null, "EXECUTION_ERROR",
                        "WORKER_FAILED", null, null)))
                .isInstanceOf(WorkerExecutionClaimRepository.ClaimFencedException.class);
        assertThat(status(fixture.taskId())).isEqualTo("RUNNING");
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM worker_execution_result WHERE task_id = ?
                """, Integer.class, fixture.taskId())).isZero();
    }

    private Fixture createRunningWork(String prefix) {
        String suffix = UUID.randomUUID().toString().replace("-", "");
        String taskId = prefix + "-" + suffix;
        String attemptId = "attempt-" + suffix;
        taskIds.add(taskId);
        jdbc.update("""
                INSERT INTO worker_execution_registration
                    (task_id, attempt_id, event_id, fencing_token, pipeline_id, pipeline_version,
                     execution_context, registration_status, registered_at)
                VALUES (?, ?, ?, 7, 'claim-result-pipeline', 'v1',
                        JSON_OBJECT(), 'REGISTERED', UTC_TIMESTAMP(6))
                """, taskId, attemptId, UUID.randomUUID().toString());
        Long registrationId = jdbc.queryForObject("""
                SELECT registration_id FROM worker_execution_registration
                WHERE task_id = ? AND attempt_id = ?
                """, Long.class, taskId, attemptId);
        jdbc.update("""
                INSERT INTO worker_execution_work_item
                    (task_id, attempt_id, registration_id, work_status, available_at,
                     claim_generation, created_at, updated_at)
                VALUES (?, ?, ?, 'READY', TIMESTAMP('1970-01-01 00:00:00'), 0,
                        UTC_TIMESTAMP(6), UTC_TIMESTAMP(6))
                """, taskId, attemptId, registrationId);
        var claim = claims.claimNext("runner-result", Duration.ofMinutes(5));
        assertThat(claim).isNotNull();
        assertThat(claim.taskId()).isEqualTo(taskId);
        claims.markRunning(claim);
        return new Fixture(taskId, claim);
    }

    private String status(String taskId) {
        return jdbc.queryForObject("""
                SELECT work_status FROM worker_execution_work_item WHERE task_id = ?
                """, String.class, taskId);
    }

    private record Fixture(String taskId, WorkerExecutionClaimRepository.Claim claim) {}
}
