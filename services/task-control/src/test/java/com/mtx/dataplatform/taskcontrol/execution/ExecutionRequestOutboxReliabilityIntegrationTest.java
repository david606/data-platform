package com.mtx.dataplatform.taskcontrol.execution;

import com.mtx.dataplatform.contracts.TaskExecutionRequestedPayload;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Exercises the persistent outbox claim protocol against the real Task Control MySQL schema.
 * These tests deliberately manipulate only lease timestamps; claim tokens and state transitions
 * remain owned by ExecutionRequestOutboxStore.
 */
@ActiveProfiles("test")
@SpringBootTest(properties = "task-control.outbox.publisher.enabled=false")
class ExecutionRequestOutboxReliabilityIntegrationTest {
    @Autowired private TaskExecutionService taskExecutionService;
    @Autowired private ExecutionRequestOutboxStore outboxStore;
    @Autowired private JdbcTemplate jdbcTemplate;
    private final List<String> taskIds = new ArrayList<>();

    @AfterEach
    void cleanFixtures() {
        for (String taskId : taskIds) {
            jdbcTemplate.update("DELETE FROM task_execution_request_outbox WHERE task_id = ?", taskId);
            jdbcTemplate.update("DELETE FROM task_execution_context_snapshot WHERE task_id = ?", taskId);
            jdbcTemplate.update("DELETE FROM task_execution_result_report WHERE task_id = ?", taskId);
            jdbcTemplate.update("DELETE FROM task_accepted_execution_result WHERE task_id = ?", taskId);
            jdbcTemplate.update("DELETE FROM task_attempt WHERE task_id = ?", taskId);
            jdbcTemplate.update("DELETE FROM task_instance WHERE task_id = ?", taskId);
        }
    }

    @Test
    void shouldRollbackTaskAttemptContextAndOutboxWhenOutboxInsertFails() {
        String suffix = java.util.UUID.randomUUID().toString().replace("-", "");
        String taskType = "OUTBOX_ATOMICITY_TEST";
        String pipelineId = "atomicity-" + suffix;
        String correlationId = "outbox-atomicity-" + suffix;
        String constraintName = "chk_test_outbox_reject_atomicity";
        boolean constraintCreated = false;

        // A narrowly scoped CHECK constraint injects a deterministic failure at the final
        // Outbox insert without requiring elevated MySQL privileges or changing server settings.
        jdbcTemplate.execute("""
                ALTER TABLE task_execution_request_outbox
                ADD CONSTRAINT chk_test_outbox_reject_atomicity
                CHECK (correlation_id NOT LIKE 'outbox-atomicity-%')
                """);
        constraintCreated = true;
        try {
            assertThatThrownBy(() -> taskExecutionService.createTask(new TaskExecutionService.TaskCreationCommand(
                    taskType, pipelineId, "v1",
                    List.of(new TaskExecutionRequestedPayload.ImmutableReference("input/atomicity", "v1")),
                    List.of(), correlationId)))
                    .isInstanceOf(DataAccessException.class);

            assertThat(jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM task_instance WHERE task_type = ?", Integer.class, taskType)).isZero();
            assertThat(jdbcTemplate.queryForObject("""
                    SELECT COUNT(*) FROM task_attempt a
                    JOIN task_instance t ON t.task_id = a.task_id
                    WHERE t.task_type = ?
                    """, Integer.class, taskType)).isZero();
            assertThat(jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM task_execution_context_snapshot WHERE pipeline_id = ?",
                    Integer.class, pipelineId)).isZero();
            assertThat(jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM task_execution_request_outbox WHERE correlation_id = ?",
                    Integer.class, correlationId)).isZero();
        } finally {
            if (constraintCreated) {
                jdbcTemplate.execute("ALTER TABLE task_execution_request_outbox DROP CHECK " + constraintName);
            }
            List<String> leftovers = jdbcTemplate.query(
                    "SELECT task_id FROM task_instance WHERE task_type = ?",
                    (rs, rowNum) -> rs.getString(1), taskType);
            for (String taskId : leftovers) {
                jdbcTemplate.update("DELETE FROM task_execution_request_outbox WHERE task_id = ?", taskId);
                jdbcTemplate.update("DELETE FROM task_execution_context_snapshot WHERE task_id = ?", taskId);
                jdbcTemplate.update("DELETE FROM task_attempt WHERE task_id = ?", taskId);
                jdbcTemplate.update("DELETE FROM task_instance WHERE task_id = ?", taskId);
            }
        }
    }

    @Test
    void shouldRejectMutableAndOutOfContractExecutionReferencesBeforePersistence() {
        var immutableInput = List.of(new TaskExecutionRequestedPayload.ImmutableReference("input/ref", "v1"));

        assertThatThrownBy(() -> taskExecutionService.createTask(new TaskExecutionService.TaskCreationCommand(
                "PIPELINE_EXECUTION", "pipeline", "latest", immutableInput, List.of(), "invalid-latest-pipeline")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("pipelineVersion must be immutable, not latest");
        assertThatThrownBy(() -> taskExecutionService.createTask(new TaskExecutionService.TaskCreationCommand(
                "PIPELINE_EXECUTION", "pipeline", "v1",
                List.of(new TaskExecutionRequestedPayload.ImmutableReference("input/ref", "LATEST")),
                List.of(), "invalid-latest-input")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("inputRefs versions must be immutable, not latest");
        assertThatThrownBy(() -> taskExecutionService.createTask(new TaskExecutionService.TaskCreationCommand(
                "T".repeat(65), "pipeline", "v1", immutableInput, List.of(), "invalid-task-type-length")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("taskType exceeds 64 characters");
        assertThatThrownBy(() -> taskExecutionService.createTask(new TaskExecutionService.TaskCreationCommand(
                "PIPELINE_EXECUTION", "P".repeat(129), "v1", immutableInput, List.of(), "invalid-pipeline-id-length")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("pipelineId exceeds 128 characters");
        assertThatThrownBy(() -> taskExecutionService.createTask(new TaskExecutionService.TaskCreationCommand(
                "PIPELINE_EXECUTION", "pipeline", "v1",
                List.of(new TaskExecutionRequestedPayload.ImmutableReference("R".repeat(1025), "v1")),
                List.of(), "invalid-reference-length")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("inputRefs.ref exceeds 1024 characters");
    }

    @Test
    void shouldAllowConcurrentPublishersToClaimDifferentRows() throws Exception {
        var assignmentA = createTask("outbox-concurrency-a");
        var assignmentB = createTask("outbox-concurrency-b");
        var ready = new CountDownLatch(2);
        var start = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var first = executor.submit(() -> claimTogether(ready, start));
            var second = executor.submit(() -> claimTogether(ready, start));
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            var firstClaim = first.get(10, TimeUnit.SECONDS);
            var secondClaim = second.get(10, TimeUnit.SECONDS);
            assertThat(firstClaim).isNotNull();
            assertThat(secondClaim).isNotNull();
            assertThat(firstClaim.id()).isNotEqualTo(secondClaim.id());
            assertThat(firstClaim.claimToken()).isNotEqualTo(secondClaim.claimToken());
            assertThat(List.of(firstClaim.eventId(), secondClaim.eventId()))
                    .containsExactlyInAnyOrder(assignmentA.eventId(), assignmentB.eventId());
        }
    }

    @Test
    void shouldFencePreviousClaimAfterLeaseTakeover() {
        var assignment = createTask("outbox-lease-takeover");
        var original = outboxStore.claimNext(Duration.ofMinutes(1));
        assertThat(original).isNotNull();
        assertThat(original.eventId()).isEqualTo(assignment.eventId());

        jdbcTemplate.update("""
                UPDATE task_execution_request_outbox
                SET lease_until = TIMESTAMPADD(SECOND, -1, UTC_TIMESTAMP(6))
                WHERE outbox_id = ?
                """, original.id());

        var replacement = outboxStore.claimNext(Duration.ofMinutes(1));
        assertThat(replacement).isNotNull();
        assertThat(replacement.id()).isEqualTo(original.id());
        assertThat(replacement.claimToken()).isNotEqualTo(original.claimToken());

        assertThatThrownBy(() -> outboxStore.markPublished(original, 0, 0))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("EXECUTION_REQUEST_OUTBOX_CLAIM_FENCED");
        assertThatThrownBy(() -> outboxStore.markRetry(original, "STALE_PUBLISH_FAILURE"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("EXECUTION_REQUEST_OUTBOX_CLAIM_FENCED");

        assertThat(jdbcTemplate.queryForObject("""
                SELECT delivery_status FROM task_execution_request_outbox WHERE outbox_id = ?
                """, String.class, replacement.id())).isEqualTo("IN_FLIGHT");
        outboxStore.markPublished(replacement, 2, 41L);
        assertThat(jdbcTemplate.queryForObject("""
                SELECT delivery_status FROM task_execution_request_outbox WHERE outbox_id = ?
                """, String.class, replacement.id())).isEqualTo("PUBLISHED");
        assertThat(jdbcTemplate.queryForObject("""
                SELECT broker_partition FROM task_execution_request_outbox WHERE outbox_id = ?
                """, Integer.class, replacement.id())).isEqualTo(2);
        assertThat(jdbcTemplate.queryForObject("""
                SELECT broker_offset FROM task_execution_request_outbox WHERE outbox_id = ?
                """, Long.class, replacement.id())).isEqualTo(41L);
    }

    @Test
    void shouldKeepEventIdentityAcrossRetry() {
        var assignment = createTask("outbox-retry-identity");
        var first = outboxStore.claimNext(Duration.ofMinutes(1));
        assertThat(first).isNotNull();
        assertThat(first.eventId()).isEqualTo(assignment.eventId());

        outboxStore.markRetry(first, "BROKER_TIMEOUT");
        assertThat(jdbcTemplate.queryForObject("""
                SELECT event_id FROM task_execution_request_outbox WHERE outbox_id = ?
                """, String.class, first.id())).isEqualTo(assignment.eventId());
        assertThat(jdbcTemplate.queryForObject("""
                SELECT attempt_count FROM task_execution_request_outbox WHERE outbox_id = ?
                """, Integer.class, first.id())).isEqualTo(1);

        jdbcTemplate.update("""
                UPDATE task_execution_request_outbox
                SET next_attempt_at = TIMESTAMPADD(SECOND, -1, UTC_TIMESTAMP(6))
                WHERE outbox_id = ?
                """, first.id());
        var retry = outboxStore.claimNext(Duration.ofMinutes(1));
        assertThat(retry).isNotNull();
        assertThat(retry.eventId()).isEqualTo(first.eventId());
        assertThat(retry.claimToken()).isNotEqualTo(first.claimToken());
    }

    private ExecutionRequestOutboxStore.Claim claimTogether(CountDownLatch ready, CountDownLatch start)
            throws InterruptedException {
        ready.countDown();
        if (!start.await(5, TimeUnit.SECONDS)) throw new IllegalStateException("Concurrent claim start timed out");
        return outboxStore.claimNext(Duration.ofMinutes(1));
    }

    private TaskExecutionService.TaskAssignment createTask(String correlationId) {
        var assignment = taskExecutionService.createTask(new TaskExecutionService.TaskCreationCommand(
                "PIPELINE_EXECUTION", "outbox-reliability-test", "v1",
                List.of(new TaskExecutionRequestedPayload.ImmutableReference("input/outbox-test", "v1")),
                List.of(), correlationId));
        taskIds.add(assignment.taskId());
        return assignment;
    }
}
