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
    void shouldTakeOverExpiredClaimedWorkWithANewGeneration() {
        Fixture fixture = createReadyWork("claim-expired-claimed");
        var oldClaim = claims.claimNext("runner-expired", Duration.ofSeconds(30));
        assertThat(oldClaim).isNotNull();
        assertThat(oldClaim.workItemId()).isEqualTo(fixture.workItemId());
        expireLease(fixture);

        assertThatThrownBy(() -> claims.markRunning(oldClaim))
                .isInstanceOf(WorkerExecutionClaimRepository.ClaimFencedException.class);
        var newClaim = claims.claimNext("runner-replacement", Duration.ofSeconds(60));

        assertThat(newClaim).isNotNull();
        assertThat(newClaim.workItemId()).isEqualTo(fixture.workItemId());
        assertThat(newClaim.claimGeneration()).isEqualTo(oldClaim.claimGeneration() + 1);
        assertThat(newClaim.claimToken()).isNotEqualTo(oldClaim.claimToken());
        assertThat(newClaim.runnerId()).isEqualTo("runner-replacement");
        assertThat(status(fixture)).isEqualTo("CLAIMED");
        assertThatThrownBy(() -> claims.markRunning(oldClaim))
                .isInstanceOf(WorkerExecutionClaimRepository.ClaimFencedException.class);
        claims.markRunning(newClaim);
        assertThat(status(fixture)).isEqualTo("RUNNING");
    }

    @Test
    void shouldTakeOverExpiredRunningWorkAndRequireNewRunnerToStartAgain() {
        Fixture fixture = createReadyWork("claim-expired-running");
        var oldClaim = claims.claimNext("runner-running-old", Duration.ofSeconds(30));
        assertThat(oldClaim).isNotNull();
        assertThat(oldClaim.workItemId()).isEqualTo(fixture.workItemId());
        claims.markRunning(oldClaim);
        expireLease(fixture);

        // Scope this takeover to the fixture: the shared test database may contain other eligible work items.
        var newClaim = claims.claimNext("runner-running-new", Duration.ofSeconds(60), fixture.taskId());
        assertThat(newClaim).isNotNull();
        assertThat(newClaim.workItemId()).isEqualTo(fixture.workItemId());
        assertThat(newClaim.claimGeneration()).isEqualTo(oldClaim.claimGeneration() + 1);
        assertThat(newClaim.claimToken()).isNotEqualTo(oldClaim.claimToken());
        assertThat(status(fixture)).isEqualTo("CLAIMED");
        assertThat(jdbc.queryForObject("""
                SELECT execution_started_at IS NULL FROM worker_execution_work_item
                WHERE work_item_id = ?
                """, Boolean.class, fixture.workItemId())).isTrue();

        assertThatThrownBy(() -> claims.renew(oldClaim, Duration.ofSeconds(30)))
                .isInstanceOf(WorkerExecutionClaimRepository.ClaimFencedException.class);
        assertThatThrownBy(() -> claims.markRunning(oldClaim))
                .isInstanceOf(WorkerExecutionClaimRepository.ClaimFencedException.class);
        claims.markRunning(newClaim);
        assertThat(status(fixture)).isEqualTo("RUNNING");
    }

    @Test
    void shouldRenewCurrentClaimAndRejectLateHeartbeat() {
        Fixture fixture = createReadyWork("claim-heartbeat");
        var claim = claims.claimNext("runner-heartbeat", Duration.ofSeconds(30));
        assertThat(claim).isNotNull();
        assertThat(claim.workItemId()).isEqualTo(fixture.workItemId());
        claims.markRunning(claim);

        var renewed = claims.renew(claim, Duration.ofSeconds(90));
        assertThat(renewed.claimGeneration()).isEqualTo(claim.claimGeneration());
        assertThat(renewed.claimToken()).isEqualTo(claim.claimToken());
        assertThat(renewed.leaseUntil()).isAfter(claim.leaseUntil());
        assertThat(jdbc.queryForObject("""
                SELECT lease_until > UTC_TIMESTAMP(6) FROM worker_execution_work_item
                WHERE work_item_id = ?
                """, Boolean.class, fixture.workItemId())).isTrue();

        expireLease(fixture);
        assertThatThrownBy(() -> claims.renew(renewed, Duration.ofSeconds(90)))
                .isInstanceOf(WorkerExecutionClaimRepository.ClaimFencedException.class);
        assertThat(status(fixture)).isEqualTo("RUNNING");
    }

    @Test
    void shouldAllowOnlyOneConcurrentRunnerToTakeOverAnExpiredClaim() throws Exception {
        Fixture fixture = createReadyWork("claim-takeover-race");
        var original = claims.claimNext("runner-before-expiry", Duration.ofSeconds(30));
        assertThat(original).isNotNull();
        assertThat(original.workItemId()).isEqualTo(fixture.workItemId());
        expireLease(fixture);

        int callers = 2;
        var ready = new CountDownLatch(callers);
        var start = new CountDownLatch(1);
        var pool = Executors.newFixedThreadPool(callers);
        try {
            var futures = new ArrayList<java.util.concurrent.Future<WorkerExecutionClaimRepository.Claim>>();
            for (int i = 0; i < callers; i++) {
                final String runner = "runner-takeover-" + i;
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    start.await();
                    return claims.claimNext(runner, Duration.ofSeconds(60));
                }));
            }
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            var first = futures.get(0).get(10, TimeUnit.SECONDS);
            var second = futures.get(1).get(10, TimeUnit.SECONDS);
            long claimsForFixture = java.util.stream.Stream.of(first, second)
                    .filter(claim -> claim != null && claim.workItemId() == fixture.workItemId())
                    .count();
            assertThat(claimsForFixture).isEqualTo(1);
            assertThat(jdbc.queryForObject("""
                    SELECT claim_generation FROM worker_execution_work_item WHERE work_item_id = ?
                    """, Long.class, fixture.workItemId())).isEqualTo(2L);
        } finally {
            pool.shutdownNow();
        }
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

    private void expireLease(Fixture fixture) {
        // Use the database clock and avoid sleeps or host-clock assumptions.
        jdbc.update("""
                UPDATE worker_execution_work_item
                SET lease_until = TIMESTAMP('1900-01-01 00:00:00'),
                    updated_at = UTC_TIMESTAMP(6)
                WHERE work_item_id = ?
                  AND work_status IN ('CLAIMED', 'RUNNING')
                """, fixture.workItemId());
    }

    @Test
    void shouldClaimOnlyTheRequestedTaskWhenOtherReadyWorkExists() {
        Fixture earlier = createReadyWork("claim-scope-earlier");
        Fixture target = createReadyWork("claim-scope-target");

        var claim = claims.claimNext("runner-scoped", Duration.ofSeconds(30), target.taskId());

        assertThat(claim).isNotNull();
        assertThat(claim.taskId()).isEqualTo(target.taskId());
        assertThat(claim.workItemId()).isEqualTo(target.workItemId());
        assertThat(claim.claimGeneration()).isEqualTo(1L);
        assertThat(status(earlier)).isEqualTo("READY");
        assertThat(status(target)).isEqualTo("CLAIMED");
    }

    @Test
    void shouldNotClaimAnotherTaskWhenTheTargetDoesNotExist() {
        Fixture other = createReadyWork("claim-scope-missing-other");

        var claim = claims.claimNext("runner-missing", Duration.ofSeconds(30),
                "missing-" + UUID.randomUUID().toString().replace("-", ""));

        assertThat(claim).isNull();
        assertThat(status(other)).isEqualTo("READY");
    }

    @Test
    void shouldNotClaimAnotherTaskWhenTheTargetIsNotEligible() {
        Fixture target = createReadyWork("claim-scope-future");
        Fixture other = createReadyWork("claim-scope-future-other");
        jdbc.update("""
                UPDATE worker_execution_work_item
                SET available_at = TIMESTAMP('2999-01-01 00:00:00')
                WHERE work_item_id = ?
                """, target.workItemId());

        var claim = claims.claimNext("runner-future", Duration.ofSeconds(30), target.taskId());

        assertThat(claim).isNull();
        assertThat(status(target)).isEqualTo("READY");
        assertThat(status(other)).isEqualTo("READY");
    }

    @Test
    void shouldNotTakeOverAnotherTasksExpiredClaimedOrRunningWork() {
        Fixture expiredClaimed = createReadyWork("claim-scope-expired-claimed");
        Fixture expiredRunning = createReadyWork("claim-scope-expired-running");
        var claimed = claims.claimNext("runner-seed-claimed", Duration.ofSeconds(30), expiredClaimed.taskId());
        var running = claims.claimNext("runner-seed-running", Duration.ofSeconds(30), expiredRunning.taskId());
        assertThat(claimed).isNotNull();
        assertThat(running).isNotNull();
        claims.markRunning(running);
        expireLease(expiredClaimed);
        expireLease(expiredRunning);

        var claim = claims.claimNext("runner-foreign", Duration.ofSeconds(30),
                "missing-" + UUID.randomUUID().toString().replace("-", ""));

        assertThat(claim).isNull();
        assertThat(status(expiredClaimed)).isEqualTo("CLAIMED");
        assertThat(status(expiredRunning)).isEqualTo("RUNNING");
        assertThat(generation(expiredClaimed)).isEqualTo(claimed.claimGeneration());
        assertThat(generation(expiredRunning)).isEqualTo(running.claimGeneration());
    }

    @Test
    void shouldStillTakeOverAnExpiredClaimForTheRequestedTaskOnly() {
        Fixture target = createReadyWork("claim-scope-own-expired");
        Fixture other = createReadyWork("claim-scope-own-other");
        var original = claims.claimNext("runner-own-old", Duration.ofSeconds(30), target.taskId());
        assertThat(original).isNotNull();
        expireLease(target);

        var replacement = claims.claimNext("runner-own-new", Duration.ofSeconds(60), target.taskId());

        assertThat(replacement).isNotNull();
        assertThat(replacement.workItemId()).isEqualTo(target.workItemId());
        assertThat(replacement.claimGeneration()).isEqualTo(original.claimGeneration() + 1);
        assertThat(status(other)).isEqualTo("READY");
    }

    @Test
    void shouldClaimOnlyTheRequestedAttemptWhenTheSameTaskHasOtherAttempts() {
        String suffix = UUID.randomUUID().toString().replace("-", "");
        String taskId = "claim-attempt-" + suffix;
        Fixture target = createReadyWork(taskId, "attempt-target-" + suffix);
        Fixture otherReady = createReadyWork(taskId, "attempt-ready-" + suffix);
        Fixture otherTask = createReadyWork("claim-attempt-other");
        Fixture expiredClaimed = createReadyWork(taskId, "attempt-claimed-" + suffix);
        Fixture expiredRunning = createReadyWork(taskId, "attempt-running-" + suffix);
        var seededClaimed = claims.claimNext(
                "seed-claimed", Duration.ofSeconds(30), taskId, expiredClaimed.attemptId());
        var seededRunning = claims.claimNext(
                "seed-running", Duration.ofSeconds(30), taskId, expiredRunning.attemptId());
        assertThat(seededClaimed).isNotNull();
        assertThat(seededRunning).isNotNull();
        claims.markRunning(seededRunning);
        expireLease(expiredClaimed);
        expireLease(expiredRunning);

        var claim = claims.claimNext("runner-exact", Duration.ofSeconds(30), taskId, target.attemptId());

        assertThat(claim).isNotNull();
        assertThat(claim.taskId()).isEqualTo(taskId);
        assertThat(claim.attemptId()).isEqualTo(target.attemptId());
        assertThat(claim.workItemId()).isEqualTo(target.workItemId());
        assertThat(status(target)).isEqualTo("CLAIMED");
        assertThat(status(otherReady)).isEqualTo("READY");
        assertThat(status(otherTask)).isEqualTo("READY");
        assertThat(status(expiredClaimed)).isEqualTo("CLAIMED");
        assertThat(generation(expiredClaimed)).isEqualTo(seededClaimed.claimGeneration());
        assertThat(status(expiredRunning)).isEqualTo("RUNNING");
        assertThat(generation(expiredRunning)).isEqualTo(seededRunning.claimGeneration());
    }

    @Test
    void shouldKeepTaskOnlyClaimBehaviorWhenAttemptIsBlank() {
        String suffix = UUID.randomUUID().toString().replace("-", "");
        String taskId = "claim-task-only-" + suffix;
        Fixture first = createReadyWork(taskId, "attempt-a-" + suffix);
        Fixture second = createReadyWork(taskId, "attempt-b-" + suffix);
        Fixture other = createReadyWork("claim-task-only-other");

        var claim = claims.claimNext("runner-task-only", Duration.ofSeconds(30), taskId, " ");

        assertThat(claim).isNotNull();
        assertThat(claim.taskId()).isEqualTo(taskId);
        assertThat(List.of(first.attemptId(), second.attemptId())).contains(claim.attemptId());
        assertThat(status(other)).isEqualTo("READY");
    }

    @Test
    void shouldKeepGlobalClaimBehaviorWhenTaskAndAttemptAreBlank() {
        Fixture fixture = createReadyWork("claim-global-blank");
        Long earliestEligible = jdbc.queryForObject("""
                SELECT work_item_id
                FROM (
                    SELECT work_item_id, available_at AS eligible_at
                    FROM worker_execution_work_item
                    WHERE work_status = 'READY'
                      AND available_at <= UTC_TIMESTAMP(6)
                    UNION ALL
                    SELECT work_item_id, lease_until AS eligible_at
                    FROM worker_execution_work_item
                    WHERE work_status = 'CLAIMED'
                      AND lease_until <= UTC_TIMESTAMP(6)
                    UNION ALL
                    SELECT work_item_id, lease_until AS eligible_at
                    FROM worker_execution_work_item
                    WHERE work_status = 'RUNNING'
                      AND lease_until <= UTC_TIMESTAMP(6)
                ) eligible
                ORDER BY eligible_at, work_item_id
                LIMIT 1
                """, Long.class);
        assertThat(earliestEligible).isEqualTo(fixture.workItemId());

        var claim = claims.claimNext("runner-global-blank", Duration.ofSeconds(30), " ", " ");

        assertThat(claim).isNotNull();
        assertThat(claim.workItemId()).isEqualTo(fixture.workItemId());
        assertThat(claim.taskId()).isEqualTo(fixture.taskId());
        assertThat(claim.attemptId()).isEqualTo(fixture.attemptId());
    }

    @Test
    void shouldRejectAttemptFilterWithoutTaskId() {
        assertThatThrownBy(() -> claims.claimNext("runner", Duration.ofSeconds(30), null, "attempt-only"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("RUNNER_TARGET_ATTEMPT_REQUIRES_TASK");
        assertThatThrownBy(() -> claims.claimNext("runner", Duration.ofSeconds(30), " ", "attempt-only"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("RUNNER_TARGET_ATTEMPT_REQUIRES_TASK");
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
        return createReadyWork(prefix + "-" + suffix, "attempt-" + suffix);
    }

    private Fixture createReadyWork(String taskId, String attemptId) {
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

    private long generation(Fixture fixture) {
        return jdbc.queryForObject("""
                SELECT claim_generation FROM worker_execution_work_item WHERE work_item_id = ?
                """, Long.class, fixture.workItemId());
    }

    private record Fixture(String taskId, String attemptId, long workItemId) {}
}
