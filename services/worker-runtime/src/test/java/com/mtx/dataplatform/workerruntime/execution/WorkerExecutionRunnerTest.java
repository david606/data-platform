package com.mtx.dataplatform.workerruntime.execution;

import com.mtx.dataplatform.workerruntime.execution.claim.WorkerExecutionClaimRepository;
import com.mtx.dataplatform.workerruntime.execution.claim.WorkerExecutionClaimRepository.Claim;
import com.mtx.dataplatform.workerruntime.execution.executor.WorkerExecutionContext;
import com.mtx.dataplatform.workerruntime.execution.executor.WorkerExecutionResult;
import com.mtx.dataplatform.workerruntime.execution.executor.WorkerExecutor;
import com.mtx.dataplatform.workerruntime.execution.executor.WorkerExecutorRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.TransactionSystemException;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

class WorkerExecutionRunnerTest {

    private WorkerExecutionClaimRepository claims;
    private ExecutionRegistrationSnapshotLoader snapshots;
    private WorkerExecutorRegistry executors;
    private IngestionRawPayloadResolver rawPayloadResolver;
    private com.mtx.dataplatform.workerruntime.execution.ods.OdsRowInputResolver odsRowInputResolver;
    private com.mtx.dataplatform.workerruntime.execution.dws.DwsWindowInputResolver dwsWindowInputResolver;
    private ClaimAwareExecutionResultService results;
    private WorkerExecutionRunner runner;
    private Claim claim;
    private ExecutionRegistrationSnapshotLoader.ExecutionSnapshot snapshot;

    @BeforeEach
    void setUp() {
        claims = mock(WorkerExecutionClaimRepository.class);
        snapshots = mock(ExecutionRegistrationSnapshotLoader.class);
        executors = mock(WorkerExecutorRegistry.class);
        rawPayloadResolver = mock(IngestionRawPayloadResolver.class);
        odsRowInputResolver = mock(
                com.mtx.dataplatform.workerruntime.execution.ods.OdsRowInputResolver.class);
        dwsWindowInputResolver = mock(
                com.mtx.dataplatform.workerruntime.execution.dws.DwsWindowInputResolver.class);
        results = mock(ClaimAwareExecutionResultService.class);
        runner = new WorkerExecutionRunner(claims, snapshots, executors, rawPayloadResolver,
                odsRowInputResolver, dwsWindowInputResolver,
                mock(com.mtx.dataplatform.workerruntime.execution.transform.DataTransformInputResolver.class),
                results);
        claim = new Claim(41, "task-41", "attempt-41", 7, 1, "claim-token",
                "runner-test", Instant.parse("2026-12-10T00:01:00Z"));
        snapshot = new ExecutionRegistrationSnapshotLoader.ExecutionSnapshot(
                9, "event-41", Instant.parse("2026-12-10T00:00:00Z"),
                "task-41", "attempt-41", 7, "PIPELINE_EXECUTION",
                "pipeline-1", "v1",
                List.of(new com.mtx.dataplatform.contracts.TaskExecutionRequestedPayload.ImmutableReference(
                        "ingestion-record/00000000-0000-0000-0000-000000000041/raw-payload",
                        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa")),
                List.of());
    }

    @Test
    void claimsStartsLoadsExecutesAndCommitsOneSuccessfulWorkItem() {
        WorkerExecutor executor = mock(WorkerExecutor.class);
        WorkerExecutionResult execution = WorkerExecutionResult.succeeded("mock-output");
        var submission = new ExecutionResultService.Submission(
                "result-event", "CREATED", "SUCCEEDED", "localmanifest://ref", "digest", "manifest");
        when(claims.claimNext("runner-test", Duration.ofSeconds(30))).thenReturn(claim);
        when(snapshots.load(claim)).thenReturn(snapshot);
        when(executors.resolve(snapshot)).thenReturn(executor);
        when(executor.execute(any(WorkerExecutionContext.class))).thenReturn(execution);
        when(results.submit(eq(claim), any(ExecutionResultRequest.class))).thenReturn(submission);

        WorkerExecutionRunner.RunResult result = runner.runOne(
                "runner-test", Duration.ofSeconds(30), Duration.ofSeconds(10));

        assertThat(result).isEqualTo(new WorkerExecutionRunner.RunResult(
                41, "task-41", "attempt-41", "result-event", "CREATED", "SUCCEEDED"));
        var order = inOrder(claims, snapshots, rawPayloadResolver, executors, executor, results);
        order.verify(claims).claimNext("runner-test", Duration.ofSeconds(30));
        order.verify(claims).markRunning(claim);
        order.verify(snapshots).load(claim);
        order.verify(executors).resolve(snapshot);
        order.verify(rawPayloadResolver).resolve(snapshot);
        order.verify(executor).execute(any(WorkerExecutionContext.class));
        order.verify(results).submit(eq(claim), any(ExecutionResultRequest.class));
        verify(claims, never()).renew(any(), any());
    }

    @Test
    void dispatchesDwsWindowRefToDwsWindowResolverInsteadOfRawPayloadResolver() {
        // 与既有 ods-row:// 用例同构：scheme 决定解析器，原始报文解析器不得被调用。
        WorkerExecutor executor = mock(WorkerExecutor.class);
        when(claims.claimNext("runner-test", Duration.ofSeconds(30))).thenReturn(claim);
        when(snapshots.load(claim)).thenReturn(dwsWindowSnapshot());
        when(executors.resolve(dwsWindowSnapshot())).thenReturn(executor);
        when(executor.execute(any(WorkerExecutionContext.class)))
                .thenReturn(WorkerExecutionResult.succeeded("dws-output"));
        when(dwsWindowInputResolver.resolve(dwsWindowSnapshot())).thenReturn(List.of(
                new com.mtx.dataplatform.workerruntime.execution.executor.ResolvedExecutionInput(
                        "dws-window://2026-12-23",
                        com.mtx.dataplatform.contracts.window.DwsWindowReference.version("2026-12-23"),
                        "application/json",
                        "{\"windowType\":\"STAT_DATE\",\"statDate\":\"2026-12-23\"}".getBytes())));
        when(results.submit(eq(claim), any(ExecutionResultRequest.class))).thenReturn(
                new ExecutionResultService.Submission(
                        "result-event", "CREATED", "SUCCEEDED", "localmanifest://ref", "digest", "manifest"));

        runner.runOne("runner-test", Duration.ofSeconds(30), Duration.ofSeconds(10));

        verify(dwsWindowInputResolver).resolve(dwsWindowSnapshot());
        verify(rawPayloadResolver, never()).resolve(any());
        verify(odsRowInputResolver, never()).resolve(any());
    }

    @Test
    void doesNotEnterExecutorOrSubmitResultWhenDwsWindowResolutionFails() {
        WorkerExecutor executor = mock(WorkerExecutor.class);
        when(claims.claimNext("runner-test", Duration.ofSeconds(30))).thenReturn(claim);
        when(snapshots.load(claim)).thenReturn(dwsWindowSnapshot());
        when(executors.resolve(dwsWindowSnapshot())).thenReturn(executor);
        when(dwsWindowInputResolver.resolve(dwsWindowSnapshot())).thenThrow(
                new com.mtx.dataplatform.workerruntime.execution.dws.DwsWindowInputResolver
                        .DwsWindowResolutionException("DWS_WINDOW_CONTENT_DIGEST_MISMATCH"));

        assertThatThrownBy(() -> runner.runOne(
                "runner-test", Duration.ofSeconds(30), Duration.ofSeconds(10)))
                .isInstanceOf(com.mtx.dataplatform.workerruntime.execution.dws
                        .DwsWindowInputResolver.DwsWindowResolutionException.class)
                .hasMessageContaining("DWS_WINDOW_CONTENT_DIGEST_MISMATCH");

        verify(executor, never()).execute(any());
        verify(results, never()).submit(any(), any());
        verify(rawPayloadResolver, never()).resolve(any());
    }

    private static ExecutionRegistrationSnapshotLoader.ExecutionSnapshot dwsWindowSnapshot() {
        return new ExecutionRegistrationSnapshotLoader.ExecutionSnapshot(
                9, "event-41", Instant.parse("2026-12-10T00:00:00Z"),
                "task-41", "attempt-41", 7, "MEITUAN_ORDER_DWS_DAILY_AGGREGATE",
                "pipeline-1", "v1",
                List.of(new com.mtx.dataplatform.contracts.TaskExecutionRequestedPayload.ImmutableReference(
                        "dws-window://2026-12-23",
                        com.mtx.dataplatform.contracts.window.DwsWindowReference.version("2026-12-23"))),
                List.of());
    }

    @Test
    void mapsStructuredExecutorFailureIntoClaimAwareResultRequest() {
        WorkerExecutor executor = mock(WorkerExecutor.class);
        when(claims.claimNext("runner-test", Duration.ofSeconds(30))).thenReturn(claim);
        when(snapshots.load(claim)).thenReturn(snapshot);
        when(executors.resolve(snapshot)).thenReturn(executor);
        when(executor.execute(any(WorkerExecutionContext.class))).thenReturn(
                WorkerExecutionResult.failed("MOCK_FAILURE", "MOCK_FAILED"));
        when(results.submit(eq(claim), any(ExecutionResultRequest.class))).thenAnswer(invocation -> {
            ExecutionResultRequest request = invocation.getArgument(1);
            assertThat(request.outcome()).isEqualTo("FAILED");
            assertThat(request.failureCategory()).isEqualTo("MOCK_FAILURE");
            assertThat(request.safeErrorCode()).isEqualTo("MOCK_FAILED");
            assertThat(request.outputContent()).isNull();
            return new ExecutionResultService.Submission(
                    "failure-event", "CREATED", "FAILED", null, null, null);
        });

        WorkerExecutionRunner.RunResult result = runner.runOne(
                "runner-test", Duration.ofSeconds(30), Duration.ofSeconds(10));

        assertThat(result.outcome()).isEqualTo("FAILED");
        verify(results).submit(eq(claim), any(ExecutionResultRequest.class));
    }

    @Test
    void doesNotEnterExecutorOrSubmitResultWhenRawInputResolutionFails() {
        WorkerExecutor executor = mock(WorkerExecutor.class);
        when(claims.claimNext("runner-test", Duration.ofSeconds(30))).thenReturn(claim);
        when(snapshots.load(claim)).thenReturn(snapshot);
        when(executors.resolve(snapshot)).thenReturn(executor);
        when(rawPayloadResolver.resolve(snapshot)).thenThrow(
                new IngestionRawPayloadResolver.RawPayloadResolutionException("DIGEST_MISMATCH"));

        assertThatThrownBy(() -> runner.runOne(
                "runner-test", Duration.ofSeconds(30), Duration.ofSeconds(10)))
                .isInstanceOf(IngestionRawPayloadResolver.RawPayloadResolutionException.class)
                .hasMessage("DIGEST_MISMATCH");

        verifyNoInteractions(executor, results);
    }

    @Test
    void doesNotClaimOrExecuteWhenQueueIsEmpty() {
        when(claims.claimNext("runner-test", Duration.ofSeconds(30))).thenReturn(null);

        assertThat(runner.runOne("runner-test",
                Duration.ofSeconds(30), Duration.ofSeconds(10))).isNull();

        verify(claims, never()).markRunning(any());
        verifyNoInteractions(snapshots, executors, rawPayloadResolver, results);
    }

    @Test
    void submitsWithTheLatestClaimAfterSuccessfulHeartbeatRenewal() throws Exception {
        WorkerExecutor executor = mock(WorkerExecutor.class);
        Claim renewedClaim = new Claim(41, "task-41", "attempt-41", 7, 1, "claim-token",
                "runner-test", Instant.parse("2026-12-10T00:02:00Z"));
        CountDownLatch executionStarted = new CountDownLatch(1);
        CountDownLatch releaseExecution = new CountDownLatch(1);
        CountDownLatch heartbeatRenewed = new CountDownLatch(1);
        when(claims.claimNext("runner-test", Duration.ofSeconds(1))).thenReturn(claim);
        when(claims.renew(any(Claim.class), eq(Duration.ofSeconds(1)))).thenAnswer(invocation -> {
            heartbeatRenewed.countDown();
            return renewedClaim;
        });
        when(snapshots.load(claim)).thenReturn(snapshot);
        when(executors.resolve(snapshot)).thenReturn(executor);
        when(executor.execute(any(WorkerExecutionContext.class))).thenAnswer(invocation -> {
            executionStarted.countDown();
            if (!releaseExecution.await(3, TimeUnit.SECONDS)) {
                throw new IllegalStateException("TEST_EXECUTOR_RELEASE_TIMEOUT");
            }
            return WorkerExecutionResult.succeeded("renewed-output");
        });
        when(results.submit(eq(renewedClaim), any(ExecutionResultRequest.class))).thenReturn(
                new ExecutionResultService.Submission(
                        "renewed-result-event", "CREATED", "SUCCEEDED",
                        "localmanifest://renewed", "digest", "manifest"));

        var caller = new java.util.concurrent.FutureTask<>(() -> runner.runOne(
                "runner-test", Duration.ofSeconds(1), Duration.ofMillis(20)));
        Thread thread = new Thread(caller, "runner-renewal-test-caller");
        thread.start();
        assertThat(executionStarted.await(1, TimeUnit.SECONDS)).isTrue();
        assertThat(heartbeatRenewed.await(2, TimeUnit.SECONDS)).isTrue();
        releaseExecution.countDown();

        assertThat(caller.get(2, TimeUnit.SECONDS).resultEventId())
                .isEqualTo("renewed-result-event");
        verify(results).submit(eq(renewedClaim), any(ExecutionResultRequest.class));
    }

    @Test
    void suppressesResultCommitWhenHeartbeatLosesTheClaimDuringExecution() throws Exception {
        WorkerExecutor executor = mock(WorkerExecutor.class);
        CountDownLatch executionStarted = new CountDownLatch(1);
        CountDownLatch releaseExecution = new CountDownLatch(1);
        CountDownLatch heartbeatFailed = new CountDownLatch(1);
        when(claims.claimNext("runner-test", Duration.ofSeconds(1))).thenReturn(claim);
        when(snapshots.load(claim)).thenReturn(snapshot);
        when(executors.resolve(snapshot)).thenReturn(executor);
        when(executor.execute(any(WorkerExecutionContext.class))).thenAnswer(invocation -> {
            executionStarted.countDown();
            if (!releaseExecution.await(3, TimeUnit.SECONDS)) {
                throw new IllegalStateException("TEST_EXECUTOR_RELEASE_TIMEOUT");
            }
            return WorkerExecutionResult.succeeded("late-output");
        });
        when(claims.renew(claim, Duration.ofSeconds(1))).thenAnswer(invocation -> {
            heartbeatFailed.countDown();
            throw new WorkerExecutionClaimRepository.ClaimFencedException(
                    "WORKER_EXECUTION_CLAIM_FENCED");
        });

        var caller = new java.util.concurrent.FutureTask<>(() -> runner.runOne(
                "runner-test", Duration.ofSeconds(1), Duration.ofMillis(20)));
        Thread thread = new Thread(caller, "runner-test-caller");
        thread.start();
        assertThat(executionStarted.await(1, TimeUnit.SECONDS)).isTrue();
        assertThat(heartbeatFailed.await(2, TimeUnit.SECONDS)).isTrue();
        releaseExecution.countDown();

        assertThatThrownBy(() -> caller.get(2, TimeUnit.SECONDS))
                .hasCauseInstanceOf(WorkerExecutionClaimRepository.ClaimFencedException.class);
        verify(results, never()).submit(any(), any());
    }

    @Test
    void leavesRunningWorkForLeaseRecoveryWhenExecutorThrows() {
        WorkerExecutor executor = mock(WorkerExecutor.class);
        when(claims.claimNext("runner-test", Duration.ofSeconds(30))).thenReturn(claim);
        when(snapshots.load(claim)).thenReturn(snapshot);
        when(executors.resolve(snapshot)).thenReturn(executor);
        when(executor.execute(any(WorkerExecutionContext.class))).thenThrow(new IllegalStateException("EXECUTOR_CRASH"));

        assertThatThrownBy(() -> runner.runOne(
                "runner-test", Duration.ofSeconds(30), Duration.ofSeconds(10)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("EXECUTOR_CRASH");

        verify(results, never()).submit(any(), any());
    }

    @Test
    void rejectsInvalidLeaseAndHeartbeatDurationsBeforeClaiming() {
        assertThatThrownBy(() -> runner.runOne(
                "runner-test", Duration.ofSeconds(10), Duration.ofSeconds(10)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("INVALID_RUNNER_LEASE_CONFIGURATION");
        verifyNoInteractions(claims, snapshots, executors, rawPayloadResolver, results);
    }

    @Test
    void emptyClaimDoesNotConsumeTheClaimBudget() {
        when(claims.claimNext("runner-test", Duration.ofSeconds(30))).thenReturn(null);
        RunnerClaimBudget budget = new RunnerClaimBudget(1);

        assertThat(runner.runOne("runner-test", Duration.ofSeconds(30), Duration.ofSeconds(10),
                null, null, budget)).isNull();
        assertThat(budget.isExhausted()).isFalse();

        runner.runOne("runner-test", Duration.ofSeconds(30), Duration.ofSeconds(10), "  ", " ", budget);

        verify(claims, times(2)).claimNext("runner-test", Duration.ofSeconds(30));
        assertThat(budget.isExhausted()).isFalse();
    }

    @Test
    void scopedClaimUsesOnlyTheRequestedTaskId() {
        when(claims.claimNext("runner-test", Duration.ofSeconds(30), "task-41")).thenReturn(claim);
        when(snapshots.load(claim)).thenReturn(snapshot);
        WorkerExecutor executor = mock(WorkerExecutor.class);
        when(executors.resolve(snapshot)).thenReturn(executor);
        when(executor.execute(any(WorkerExecutionContext.class))).thenReturn(WorkerExecutionResult.succeeded("mock-executor-output"));
        when(results.submit(eq(claim), any(ExecutionResultRequest.class))).thenReturn(
                new ExecutionResultService.Submission(
                        "scoped-event", "CREATED", "SUCCEEDED", "ref", "digest", "manifest"));

        WorkerExecutionRunner.RunResult result = runner.runOne(
                "runner-test", Duration.ofSeconds(30), Duration.ofSeconds(10), "task-41", null, null);

        assertThat(result.taskId()).isEqualTo("task-41");
        verify(claims, never()).claimNext(eq("runner-test"), eq(Duration.ofSeconds(30)));
        verify(claims).claimNext("runner-test", Duration.ofSeconds(30), "task-41");
    }

    @Test
    void failedExecutorDoesNotAllowASecondClaimWhenTheBudgetIsOne() {
        WorkerExecutor executor = mock(WorkerExecutor.class);
        when(claims.claimNext("runner-test", Duration.ofSeconds(30))).thenReturn(claim);
        when(snapshots.load(claim)).thenReturn(snapshot);
        when(executors.resolve(snapshot)).thenReturn(executor);
        when(executor.execute(any(WorkerExecutionContext.class))).thenReturn(
                WorkerExecutionResult.failed("MOCK_EXECUTOR_FAILURE", "MOCK_EXECUTOR_FAILED"));
        when(results.submit(eq(claim), any(ExecutionResultRequest.class))).thenReturn(
                new ExecutionResultService.Submission(
                        "failure-event", "CREATED", "FAILED", null, null, null));
        RunnerClaimBudget budget = new RunnerClaimBudget(1);

        assertThat(runner.runOne("runner-test", Duration.ofSeconds(30), Duration.ofSeconds(10),
                null, null, budget).outcome()).isEqualTo("FAILED");
        assertThat(runner.runOne("runner-test", Duration.ofSeconds(30), Duration.ofSeconds(10),
                null, null, budget)).isNull();

        verify(claims, times(1)).claimNext("runner-test", Duration.ofSeconds(30));
    }

    @Test
    void executorExceptionDoesNotAllowASecondClaimWhenTheBudgetIsOne() {
        WorkerExecutor executor = mock(WorkerExecutor.class);
        when(claims.claimNext("runner-test", Duration.ofSeconds(30))).thenReturn(claim);
        when(snapshots.load(claim)).thenReturn(snapshot);
        when(executors.resolve(snapshot)).thenReturn(executor);
        when(executor.execute(any(WorkerExecutionContext.class))).thenThrow(new IllegalStateException("EXECUTOR_CRASH"));
        RunnerClaimBudget budget = new RunnerClaimBudget(1);

        assertThatThrownBy(() -> runner.runOne(
                "runner-test", Duration.ofSeconds(30), Duration.ofSeconds(10), null, null, budget))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("EXECUTOR_CRASH");
        assertThat(runner.runOne("runner-test", Duration.ofSeconds(30), Duration.ofSeconds(10),
                null, null, budget)).isNull();

        verify(claims, times(1)).claimNext("runner-test", Duration.ofSeconds(30));
        verify(results, never()).submit(any(), any());
    }

    @Test
    void concurrentRunnersCannotExceedTheClaimBudget() throws Exception {
        WorkerExecutor executor = mock(WorkerExecutor.class);
        AtomicInteger claimCalls = new AtomicInteger();
        when(claims.claimNext("runner-test", Duration.ofSeconds(30))).thenAnswer(invocation -> {
            claimCalls.incrementAndGet();
            return claim;
        });
        when(snapshots.load(claim)).thenReturn(snapshot);
        when(executors.resolve(snapshot)).thenReturn(executor);
        when(executor.execute(any(WorkerExecutionContext.class))).thenReturn(WorkerExecutionResult.succeeded("mock-executor-output"));
        when(results.submit(eq(claim), any(ExecutionResultRequest.class))).thenReturn(
                new ExecutionResultService.Submission(
                        "concurrent-event", "CREATED", "SUCCEEDED", "ref", "digest", "manifest"));
        RunnerClaimBudget budget = new RunnerClaimBudget(1);
        var pool = Executors.newFixedThreadPool(2);
        try {
            var first = pool.submit(() -> runner.runOne(
                    "runner-test", Duration.ofSeconds(30), Duration.ofSeconds(10), null, null, budget));
            var second = pool.submit(() -> runner.runOne(
                    "runner-test", Duration.ofSeconds(30), Duration.ofSeconds(10), null, null, budget));
            var one = first.get(3, TimeUnit.SECONDS);
            var two = second.get(3, TimeUnit.SECONDS);
            long successes = java.util.stream.Stream.of(one, two).filter(result -> result != null).count();
            assertThat(successes).isEqualTo(1);
            assertThat(claimCalls.get()).isEqualTo(1);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void transactionSystemExceptionKeepsTheClaimBudget() {
        when(claims.claimNext("runner-test", Duration.ofSeconds(30)))
                .thenThrow(new TransactionSystemException("commit uncertain"));
        RunnerClaimBudget budget = new RunnerClaimBudget(1);

        assertThatThrownBy(() -> runner.runOne(
                "runner-test", Duration.ofSeconds(30), Duration.ofSeconds(10), null, null, budget))
                .isInstanceOf(TransactionSystemException.class);
        assertThat(budget.isExhausted()).isTrue();
        assertThat(runner.runOne(
                "runner-test", Duration.ofSeconds(30), Duration.ofSeconds(10), null, null, budget)).isNull();

        verify(claims, times(1)).claimNext("runner-test", Duration.ofSeconds(30));
    }

    @Test
    void runtimeExceptionFromClaimKeepsTheClaimBudget() {
        when(claims.claimNext("runner-test", Duration.ofSeconds(30), "task-41", "attempt-41"))
                .thenThrow(new IllegalStateException("WORKER_EXECUTION_CLAIM_LOST"));
        RunnerClaimBudget budget = new RunnerClaimBudget(1);

        assertThatThrownBy(() -> runner.runOne(
                "runner-test", Duration.ofSeconds(30), Duration.ofSeconds(10),
                "task-41", "attempt-41", budget))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("WORKER_EXECUTION_CLAIM_LOST");
        assertThat(runner.runOne(
                "runner-test", Duration.ofSeconds(30), Duration.ofSeconds(10),
                "task-41", "attempt-41", budget)).isNull();

        verify(claims, times(1)).claimNext("runner-test", Duration.ofSeconds(30), "task-41", "attempt-41");
    }

    @Test
    void errorFromClaimKeepsTheClaimBudget() {
        when(claims.claimNext("runner-test", Duration.ofSeconds(30)))
                .thenThrow(new Error("CLAIM_COMMIT_UNCERTAIN"));
        RunnerClaimBudget budget = new RunnerClaimBudget(1);

        assertThatThrownBy(() -> runner.runOne(
                "runner-test", Duration.ofSeconds(30), Duration.ofSeconds(10), null, null, budget))
                .isInstanceOf(Error.class)
                .hasMessage("CLAIM_COMMIT_UNCERTAIN");
        assertThat(budget.isExhausted()).isTrue();
        assertThat(runner.runOne(
                "runner-test", Duration.ofSeconds(30), Duration.ofSeconds(10), null, null, budget)).isNull();

        verify(claims, times(1)).claimNext("runner-test", Duration.ofSeconds(30));
    }
}
