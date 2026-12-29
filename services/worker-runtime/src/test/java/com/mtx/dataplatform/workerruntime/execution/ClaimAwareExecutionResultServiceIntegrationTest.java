package com.mtx.dataplatform.workerruntime.execution;

import com.mtx.dataplatform.workerruntime.DisableWorkerRunner;
import com.mtx.dataplatform.workerruntime.execution.claim.WorkerExecutionClaimRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.UncategorizedSQLException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** 针对真实 MySQL 验证 Claim 的栅栏隔离（fencing），以及 result/outbox/work-item 的原子提交。 */
@ActiveProfiles("test")
@SpringBootTest(properties = {
        "spring.kafka.listener.auto-startup=false",
        "worker-runtime.outbox.publisher.enabled=false",
        "spring.main.allow-bean-definition-overriding=true"
})
class ClaimAwareExecutionResultServiceIntegrationTest implements DisableWorkerRunner {
    @Autowired private JdbcTemplate jdbc;
    @Autowired private WorkerExecutionClaimRepository claims;
    @Autowired private ClaimAwareExecutionResultService results;
    @Value("${worker-runtime.output.root}") private String outputRoot;

    @Autowired private OutputWriterTransactionBoundaryProbe writerProbe;

    @TestConfiguration
    static class OutputWriterTransactionBoundaryProbe {
        private static final AtomicReference<WorkerOutputWriter> PROBE_WRITER = new AtomicReference<>();

        private final AtomicReference<String> expireTaskAfterWrite = new AtomicReference<>();

        void expireClaimAfterNextWrite(String taskId) {
            expireTaskAfterWrite.set(taskId);
        }

        WorkerOutputWriter writer() {
            return PROBE_WRITER.get();
        }

        /**
         * 用同名 Bean Definition 替换默认的 Local Writer 别名。
         * 事务外写入和写后 Claim 失效都要经过返回的这个实例，不能退回别名指向的 Local Writer。
         */
        @Bean(name = ClaimAwareWorkerOutputWriterConfiguration.CLAIM_AWARE_WRITER_BEAN_NAME)
        WorkerOutputWriter outputWriterOutsideControlTransaction(
                LocalWorkerOutputWriter delegate,
                JdbcTemplate jdbc
        ) {
            WorkerOutputWriter probe = (taskId, attemptId, fencingToken, claimGeneration, outputContent) -> {
                if (TransactionSynchronizationManager.isActualTransactionActive()) {
                    throw new AssertionError("Physical output write must not run inside a MySQL transaction");
                }
                WorkerOutputWriter.OutputArtifact artifact = delegate.persistForClaim(
                        taskId, attemptId, fencingToken, claimGeneration, outputContent
                );
                if (taskId.equals(expireTaskAfterWrite.getAndSet(null))) {
                    // 模拟在物理 I/O 仍在进行时，另一个参与者让该 Claim 过期或被撤销。
                    jdbc.update("""
                            UPDATE worker_execution_work_item
                            SET lease_until = TIMESTAMP('2000-01-01 00:00:00')
                            WHERE task_id = ?
                            """, taskId);
                }
                return artifact;
            };
            PROBE_WRITER.set(probe);
            return probe;
        }
    }

    private final List<String> taskIds = new ArrayList<>();

    @BeforeEach
    void claimAwareUsesTheNamedProbeWriter() {
        assertThat(ReflectionTestUtils.getField(results, "outputWriter")).isSameAs(writerProbe.writer());
    }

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
        var request = new ExecutionResultRequest(7, "SUCCEEDED", "{\"rows\":[{\"order_id\":\"A-1\"},{\"order_id\":\"A-2\"}]}",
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
                new ExecutionResultRequest(7, "SUCCEEDED", "{\"rows\":[{\"order_id\":\"A-9\"}]}",
                        null, null, "correlation-1", "cause-1")))
                .isInstanceOf(ExecutionResultService.ExecutionConflictException.class)
                .hasMessage("EXECUTION_RESULT_CONFLICT");
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM worker_event_outbox WHERE task_id = ?
                """, Integer.class, fixture.taskId())).isEqualTo(1);
    }

    @Test
    void leavesOnlyAnIsolatedArtifactWhenClaimExpiresDuringPhysicalWrite() throws Exception {
        Fixture fixture = createRunningWork("claim-expire-write");
        String output = "{\"rows\":[{\"order_id\":\"written-before-fence-check\"}]}";
        writerProbe.expireClaimAfterNextWrite(fixture.taskId());

        assertThatThrownBy(() -> results.submit(fixture.claim(),
                new ExecutionResultRequest(7, "SUCCEEDED", output,
                        null, null, "correlation-expired-write", "cause-expired-write")))
                .isInstanceOf(WorkerExecutionClaimRepository.ClaimFencedException.class)
                .hasMessage("WORKER_EXECUTION_CLAIM_FENCED");

        Path generationDirectory = Path.of(outputRoot, fixture.taskId(),
                fixture.claim().attemptId(), Long.toString(fixture.claim().fencingToken()),
                Long.toString(fixture.claim().claimGeneration()));
        assertThat(Files.exists(generationDirectory.resolve("objects/output.json"))).isTrue();
        assertThat(Files.exists(generationDirectory.resolve("manifest.json"))).isTrue();
        assertNoResultFacts(fixture.taskId());
        assertThat(status(fixture.taskId())).isEqualTo("RUNNING");
    }

    @Test
    void commitsFailedResultWithoutCreatingOutputArtifact() {
        Fixture fixture = createRunningWork("claim-result-failed");
        var request = new ExecutionResultRequest(7, "FAILED", null,
                "EXECUTION_ERROR", "WORKER_FAILED", "correlation-failed", "cause-failed");

        var result = results.submit(fixture.claim(), request);

        assertThat(result.disposition()).isEqualTo("CREATED");
        assertThat(result.outcome()).isEqualTo("FAILED");
        assertThat(result.outputManifestRef()).isNull();
        assertThat(result.resultDigest()).isNull();
        assertThat(status(fixture.taskId())).isEqualTo("RESULT_REPORTED");
        assertThat(jdbc.queryForObject("""
                SELECT outcome FROM worker_execution_result WHERE task_id = ?
                """, String.class, fixture.taskId())).isEqualTo("FAILED");
        String event = jdbc.queryForObject("""
                SELECT event_payload FROM worker_event_outbox WHERE task_id = ?
                """, String.class, fixture.taskId());
        assertThat(event).contains("task.execution.failed")
                .contains("EXECUTION_ERROR").contains("WORKER_FAILED")
                .doesNotContain("outputManifestRef");
    }

    @Test
    void rejectsInvalidCorrelationAndCausationBeforeWritingAnyFacts() {
        Fixture fixture = createRunningWork("claim-result-invalid-context");

        assertThatThrownBy(() -> results.submit(fixture.claim(),
                new ExecutionResultRequest(7, "FAILED", null,
                        "EXECUTION_ERROR", "WORKER_FAILED", "invalid correlation", null)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("INVALID_CORRELATION_ID");
        assertThatThrownBy(() -> results.submit(fixture.claim(),
                new ExecutionResultRequest(7, "FAILED", null,
                        "EXECUTION_ERROR", "WORKER_FAILED", "correlation-valid", "x".repeat(129))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("INVALID_CAUSATION_ID");
        assertNoResultFacts(fixture.taskId());
        assertThat(status(fixture.taskId())).isEqualTo("RUNNING");
    }

    @Test
    void rollsBackResultAndWorkItemWhenOutboxInsertFails() {
        Fixture fixture = createRunningWork("claim-result-outbox-fail");
        jdbc.execute("""
                ALTER TABLE worker_event_outbox
                ADD CONSTRAINT chk_test_worker_outbox_task_guard
                CHECK (task_id NOT LIKE 'claim-result-outbox-fail-%')
                """);
        try {
            assertThatThrownBy(() -> results.submit(fixture.claim(),
                    new ExecutionResultRequest(7, "FAILED", null,
                            "EXECUTION_ERROR", "WORKER_FAILED", null, null)))
                    .isInstanceOf(UncategorizedSQLException.class);
            assertNoResultFacts(fixture.taskId());
            assertThat(status(fixture.taskId())).isEqualTo("RUNNING");
        } finally {
            jdbc.execute("ALTER TABLE worker_event_outbox DROP CHECK chk_test_worker_outbox_task_guard");
        }
    }

    @Test
    void leavesOnlyAnIsolatedOutputOrphanWhenOutboxInsertFailsAfterOutputWrite() throws Exception {
        Fixture fixture = createRunningWork("claim-result-output-orphan");
        String output = "{\"rows\":[{\"order_id\":\"orphan-safe\"}]}";
        jdbc.execute("""
                ALTER TABLE worker_event_outbox
                ADD CONSTRAINT chk_test_worker_output_orphan_guard
                CHECK (task_id NOT LIKE 'claim-result-output-orphan-%')
                """);
        try {
            assertThatThrownBy(() -> results.submit(fixture.claim(),
                    new ExecutionResultRequest(7, "SUCCEEDED", output,
                            null, null, "correlation-orphan", "cause-orphan")))
                    .isInstanceOf(UncategorizedSQLException.class);

            Path generationDirectory = Path.of(outputRoot, fixture.taskId(),
                    fixture.claim().attemptId(), Long.toString(fixture.claim().fencingToken()),
                    Long.toString(fixture.claim().claimGeneration()));
            assertThat(Files.exists(generationDirectory.resolve("objects/output.json"))).isTrue();
            assertThat(Files.exists(generationDirectory.resolve("manifest.json"))).isTrue();
            assertNoResultFacts(fixture.taskId());
            assertThat(status(fixture.taskId())).isEqualTo("RUNNING");
        } finally {
            jdbc.execute("ALTER TABLE worker_event_outbox DROP CHECK chk_test_worker_output_orphan_guard");
        }
    }

    @Test
    void rollsBackOutboxAndWorkItemWhenResultInsertFails() {
        Fixture fixture = createRunningWork("claim-result-row-fail");
        jdbc.execute("""
                ALTER TABLE worker_execution_result
                ADD CONSTRAINT chk_test_worker_result_task_guard
                CHECK (task_id NOT LIKE 'claim-result-row-fail-%')
                """);
        try {
            assertThatThrownBy(() -> results.submit(fixture.claim(),
                    new ExecutionResultRequest(7, "FAILED", null,
                            "EXECUTION_ERROR", "WORKER_FAILED", null, null)))
                    .isInstanceOf(UncategorizedSQLException.class);
            assertNoResultFacts(fixture.taskId());
            assertThat(status(fixture.taskId())).isEqualTo("RUNNING");
        } finally {
            jdbc.execute("ALTER TABLE worker_execution_result DROP CHECK chk_test_worker_result_task_guard");
        }
    }

    @Test
    void serializesConcurrentExactSubmissionsIntoOneCreatedAndOneDuplicate() throws Exception {
        Fixture fixture = createRunningWork("claim-result-same-race");
        var request = new ExecutionResultRequest(7, "FAILED", null,
                "EXECUTION_ERROR", "WORKER_FAILED", "correlation-same", "cause-same");
        List<String> dispositions = runConcurrentSubmissions(fixture, request, request);

        assertThat(dispositions).containsExactlyInAnyOrder("CREATED", "DUPLICATE");
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM worker_execution_result WHERE task_id = ?
                """, Integer.class, fixture.taskId())).isEqualTo(1);
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM worker_event_outbox WHERE task_id = ?
                """, Integer.class, fixture.taskId())).isEqualTo(1);
        assertThat(status(fixture.taskId())).isEqualTo("RESULT_REPORTED");
    }

    @Test
    void serializesConcurrentConflictingSubmissionsWithOnlyOneCommittedResult() throws Exception {
        Fixture fixture = createRunningWork("claim-result-race-conflict");
        var first = new ExecutionResultRequest(7, "FAILED", null,
                "EXECUTION_ERROR", "WORKER_FAILED", "correlation-a", "cause-a");
        var second = new ExecutionResultRequest(7, "FAILED", null,
                "EXECUTION_TIMEOUT", "WORKER_TIMEOUT", "correlation-b", "cause-b");
        List<String> outcomes = runConcurrentSubmissions(fixture, first, second);

        assertThat(outcomes).containsExactlyInAnyOrder("CREATED", "CONFLICT");
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM worker_execution_result WHERE task_id = ?
                """, Integer.class, fixture.taskId())).isEqualTo(1);
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM worker_event_outbox WHERE task_id = ?
                """, Integer.class, fixture.taskId())).isEqualTo(1);
        assertThat(status(fixture.taskId())).isEqualTo("RESULT_REPORTED");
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
        assertNoResultFacts(fixture.taskId());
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
        assertNoResultFacts(fixture.taskId());
    }

    private List<String> runConcurrentSubmissions(
            Fixture fixture, ExecutionResultRequest first, ExecutionResultRequest second
    ) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            Future<String> a = pool.submit(() -> submitConcurrently(fixture, first, ready, start));
            Future<String> b = pool.submit(() -> submitConcurrently(fixture, second, ready, start));
            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            return List.of(a.get(30, TimeUnit.SECONDS), b.get(30, TimeUnit.SECONDS));
        } finally {
            pool.shutdownNow();
        }
    }

    private String submitConcurrently(
            Fixture fixture, ExecutionResultRequest request,
            CountDownLatch ready, CountDownLatch start
    ) throws Exception {
        ready.countDown();
        if (!start.await(10, TimeUnit.SECONDS)) {
            throw new IllegalStateException("CONCURRENT_RESULT_TEST_START_TIMEOUT");
        }
        try {
            return results.submit(fixture.claim(), request).disposition();
        } catch (ExecutionResultService.ExecutionConflictException exception) {
            return "CONFLICT";
        }
    }

    private void assertNoResultFacts(String taskId) {
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM worker_execution_result WHERE task_id = ?
                """, Integer.class, taskId)).isZero();
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM worker_event_outbox WHERE task_id = ?
                """, Integer.class, taskId)).isZero();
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
