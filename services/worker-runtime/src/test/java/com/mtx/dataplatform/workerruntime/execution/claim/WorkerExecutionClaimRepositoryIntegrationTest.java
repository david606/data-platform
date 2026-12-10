package com.mtx.dataplatform.workerruntime.execution.claim;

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
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Uses the Compose MySQL test database to verify claim locking, state transitions and fencing.
 */
@ActiveProfiles("test")
@SpringBootTest(properties = {
        "spring.kafka.listener.auto-startup=false",
        "worker-runtime.outbox.publisher.enabled=false"
})
class WorkerExecutionClaimRepositoryIntegrationTest {
    @Autowired private JdbcTemplate jdbc;
    @Autowired private WorkerExecutionClaimRepository claims;

    private final List<String> taskIds = new ArrayList<>();

    @AfterEach
    void cleanFixtures() {
        for (String taskId : taskIds) {
            jdbc.update("DELETE FROM worker_execution_work_item WHERE task_id = ?", taskId);
            jdbc.update("DELETE FROM worker_execution_registration WHERE task_id = ?", taskId);
        }
    }

    @Test
    void shouldClaimReadyWorkAndMoveItToRunningWithCurrentClaim() {
        Fixture fixture = createReadyWork("claim-single");
        var claim = claims.claimNext("runner-single", Duration.ofSeconds(30));

        assertThat(claim).isNotNull();
        assertThat(claim.workItemId()).isEqualTo(fixture.workItemId());
        assertThat(claim.taskId()).isEqualTo(fixture.taskId());
        assertThat(claim.attemptId()).isEqualTo(fixture.attemptId());
        assertThat(claim.fencingToken()).isEqualTo(7L);
        assertThat(claim.claimGeneration()).isEqualTo(1L);
        assertThat(claim.claimToken()).isNotBlank();
        assertThat(claim.runnerId()).isEqualTo("runner-single");
        assertThat(jdbc.queryForObject("""
                SELECT lease_until > UTC_TIMESTAMP(6) FROM worker_execution_work_item
                WHERE work_item_id = ?
                """, Boolean.class, fixture.workItemId())).isTrue();

        claims.markRunning(claim);
        assertThat(status(fixture)).isEqualTo("RUNNING");
        assertThat(jdbc.queryForObject("""
                SELECT execution_started_at IS NOT NULL FROM worker_execution_work_item
                WHERE work_item_id = ?
                """, Boolean.class, fixture.workItemId())).isTrue();
    }

    @Test
    void shouldNotClaimTheSameWorkItemTwice() {
        Fixture fixture = createReadyWork("claim-no-work");
        var first = claims.claimNext("runner-first", Duration.ofSeconds(30));
        assertThat(first).isNotNull();
        assertThat(first.workItemId()).isEqualTo(fixture.workItemId());

        var next = claims.claimNext("runner-second", Duration.ofSeconds(30));
        if (next != null) {
            assertThat(next.workItemId()).isNotEqualTo(fixture.workItemId());
        }
        assertThat(status(fixture)).isEqualTo("CLAIMED");
    }

    @Test
    void shouldRejectExpiredClaimAndKeepItOutOfReadyQueue() {
        Fixture fixture = createReadyWork("claim-expired");
        var claim = claims.claimNext("runner-expired", Duration.ofSeconds(30));
        assertThat(claim).isNotNull();
        assertThat(claim.workItemId()).isEqualTo(fixture.workItemId());

        // Move the lease into the past using the database clock; no sleeps or host-clock assumptions.
        jdbc.update("""
                UPDATE worker_execution_work_item
                SET lease_until = TIMESTAMP('2000-01-01 00:00:00'),
                    updated_at = UTC_TIMESTAMP(6)
                WHERE work_item_id = ? AND work_status = 'CLAIMED'
                """, fixture.workItemId());

        assertThatThrownBy(() -> claims.markRunning(claim))
                .isInstanceOf(WorkerExecutionClaimRepository.ClaimFencedException.class)
                .hasMessage("WORKER_EXECUTION_CLAIM_FENCED");
        assertThat(status(fixture)).isEqualTo("CLAIMED");

        // Expiry alone does not authorize takeover: this repository only selects READY rows.
        var anotherClaim = claims.claimNext("runner-after-expiry", Duration.ofSeconds(30));
        if (anotherClaim != null) {
            assertThat(anotherClaim.workItemId()).isNotEqualTo(fixture.workItemId());
        }
        assertThat(status(fixture)).isEqualTo("CLAIMED");
    }

    @Test
    void shouldRejectStaleClaimTokenAndGeneration() {
        Fixture fixture = createReadyWork("claim-stale");
        var claim = claims.claimNext("runner-current", Duration.ofSeconds(30));
        assertThat(claim).isNotNull();

        var staleToken = new WorkerExecutionClaimRepository.Claim(
                claim.workItemId(), claim.taskId(), claim.attemptId(), claim.fencingToken(),
                claim.claimGeneration(), UUID.randomUUID().toString(), claim.runnerId(), claim.leaseUntil());
        assertThatThrownBy(() -> claims.markRunning(staleToken))
                .isInstanceOf(WorkerExecutionClaimRepository.ClaimFencedException.class)
                .hasMessage("WORKER_EXECUTION_CLAIM_FENCED");
        assertThat(status(fixture)).isEqualTo("CLAIMED");

        var staleGeneration = new WorkerExecutionClaimRepository.Claim(
                claim.workItemId(), claim.taskId(), claim.attemptId(), claim.fencingToken(),
                claim.claimGeneration() + 1, claim.claimToken(), claim.runnerId(), claim.leaseUntil());
        assertThatThrownBy(() -> claims.markRunning(staleGeneration))
                .isInstanceOf(WorkerExecutionClaimRepository.ClaimFencedException.class)
                .hasMessage("WORKER_EXECUTION_CLAIM_FENCED");
        assertThat(status(fixture)).isEqualTo("CLAIMED");
    }

    @Test
    void shouldAllowConcurrentRunnersToClaimDifferentReadyWorkItems() throws Exception {
        Fixture first = createReadyWork("claim-concurrent-a");
        Fixture second = createReadyWork("claim-concurrent-b");
        int callers = 2;
        var ready = new CountDownLatch(callers);
        var start = new CountDownLatch(1);
        var pool = Executors.newFixedThreadPool(callers);
        try {
            var futures = new ArrayList<java.util.concurrent.Future<WorkerExecutionClaimRepository.Claim>>();
            for (int i = 0; i < callers; i++) {
                final String runner = "runner-concurrent-" + i;
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    start.await();
                    return claims.claimNext(runner, Duration.ofSeconds(30));
                }));
            }
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            var one = futures.get(0).get(10, TimeUnit.SECONDS);
            var two = futures.get(1).get(10, TimeUnit.SECONDS);
            assertThat(one).isNotNull();
            assertThat(two).isNotNull();
            assertThat(List.of(one.workItemId(), two.workItemId()))
                    .containsExactlyInAnyOrder(first.workItemId(), second.workItemId());
            assertThat(one.claimToken()).isNotEqualTo(two.claimToken());
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void shouldRejectInvalidLeaseAndRunnerInputs() {
        assertThatThrownBy(() -> claims.claimNext(" ", Duration.ofSeconds(1)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("INVALID_RUNNERID");
        assertThatThrownBy(() -> claims.claimNext("runner", Duration.ZERO))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("INVALID_CLAIM_LEASE_DURATION");
    }

    private Fixture createReadyWork(String prefix) {
        String suffix = UUID.randomUUID().toString().replace("-", "");
        String taskId = prefix + "-" + suffix;
        String attemptId = "attempt-" + suffix;
        String eventId = UUID.randomUUID().toString();
        taskIds.add(taskId);
        jdbc.update("""
                INSERT INTO worker_execution_registration
                    (task_id, attempt_id, event_id, fencing_token, pipeline_id, pipeline_version,
                     execution_context, registration_status, registered_at)
                VALUES (?, ?, ?, 7, 'claim-test-pipeline', 'v1',
                        JSON_OBJECT(), 'REGISTERED', UTC_TIMESTAMP(6))
                """, taskId, attemptId, eventId);
        Long registrationId = jdbc.queryForObject("""
                SELECT registration_id FROM worker_execution_registration
                WHERE task_id = ? AND attempt_id = ?
                """, Long.class, taskId, attemptId);
        jdbc.update("""
                INSERT INTO worker_execution_work_item
                    (task_id, attempt_id, registration_id, work_status, available_at,
                     claim_generation, created_at, updated_at)
                VALUES (?, ?, ?, 'READY', TIMESTAMP('2000-01-01 00:00:00'), 0, UTC_TIMESTAMP(6), UTC_TIMESTAMP(6))
                """, taskId, attemptId, registrationId);
        Long workItemId = jdbc.queryForObject("""
                SELECT work_item_id FROM worker_execution_work_item
                WHERE task_id = ? AND attempt_id = ?
                """, Long.class, taskId, attemptId);
        return new Fixture(taskId, attemptId, workItemId);
    }

    private String status(Fixture fixture) {
        return jdbc.queryForObject("""
                SELECT work_status FROM worker_execution_work_item WHERE work_item_id = ?
                """, String.class, fixture.workItemId());
    }

    private record Fixture(String taskId, String attemptId, long workItemId) {}
}
