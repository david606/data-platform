package com.mtx.dataplatform.workerruntime.execution;

import com.mtx.dataplatform.workerruntime.execution.claim.WorkerExecutionClaimRepository;
import com.mtx.dataplatform.workerruntime.execution.executor.WorkerExecutorRegistry;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

class WorkerExecutionPollingLoopTest {

    @Test
    void boundsConcurrentRunnerInvocationsAndStopsDispatchBeforeDraining() throws Exception {
        WorkerExecutionRunner runner = mock(WorkerExecutionRunner.class);
        CountDownLatch twoWorkersEntered = new CountDownLatch(2);
        CountDownLatch releaseWorkers = new CountDownLatch(1);
        AtomicInteger active = new AtomicInteger();
        AtomicInteger maximumActive = new AtomicInteger();
        AtomicInteger invocations = new AtomicInteger();

        when(runner.runOne(anyString(), any(), any())).thenAnswer(invocation -> {
            invocations.incrementAndGet();
            int current = active.incrementAndGet();
            maximumActive.accumulateAndGet(current, Math::max);
            twoWorkersEntered.countDown();
            try {
                if (!releaseWorkers.await(3, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("TEST_WORKER_RELEASE_TIMEOUT");
                }
                return null;
            } finally {
                active.decrementAndGet();
            }
        });

        WorkerExecutionPollingLoop loop = new WorkerExecutionPollingLoop(
                runner, Duration.ofMillis(10), 2,
                Duration.ofSeconds(30), Duration.ofSeconds(10), Duration.ofSeconds(2));
        loop.start();
        assertThat(twoWorkersEntered.await(2, TimeUnit.SECONDS)).isTrue();
        assertThat(maximumActive.get()).isEqualTo(2);
        assertThat(invocations.get()).isEqualTo(2);
        verify(runner, times(2)).runOne(startsWith("worker-runtime-"),
                eq(Duration.ofSeconds(30)), eq(Duration.ofSeconds(10)));

        AtomicReference<Throwable> stopFailure = new AtomicReference<>();
        Thread stopper = new Thread(() -> {
            try {
                loop.stop();
            } catch (Throwable throwable) {
                stopFailure.set(throwable);
            }
        }, "worker-runner-stop-test");
        stopper.start();
        releaseWorkers.countDown();
        stopper.join(2500);

        assertThat(stopper.isAlive()).isFalse();
        assertThat(stopFailure.get()).isNull();
        assertThat(loop.isRunning()).isFalse();
        assertThat(active.get()).isZero();
        assertThat(invocations.get()).isEqualTo(2);
    }

    @Test
    void validatesHeartbeatAndLeaseRelationshipBeforeStarting() {
        WorkerExecutionRunner runner = mock(WorkerExecutionRunner.class);

        assertThatThrownBy(() -> new WorkerExecutionPollingLoop(
                runner, Duration.ofMillis(10), 1,
                Duration.ofSeconds(10), Duration.ofSeconds(10), Duration.ofSeconds(1)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("RUNNER_CONFIGURATION_INVALID");

        verifyNoInteractions(runner);
    }

    @Test
    void rejectsConcurrencyOutsideTheSupportedBound() {
        WorkerExecutionRunner runner = mock(WorkerExecutionRunner.class);

        assertThatThrownBy(() -> new WorkerExecutionPollingLoop(
                runner, Duration.ofSeconds(1), 257,
                Duration.ofSeconds(30), Duration.ofSeconds(10), Duration.ofSeconds(1)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("RUNNER_CONFIGURATION_INVALID");
    }

    @Test
    void stopsFurtherClaimsAfterTheBudgetIsConsumedWithoutCancellingTheCurrentAttempt() throws Exception {
        WorkerExecutionRunner runner = mock(WorkerExecutionRunner.class);
        CountDownLatch executionEntered = new CountDownLatch(1);
        CountDownLatch releaseExecution = new CountDownLatch(1);
        AtomicInteger calls = new AtomicInteger();
        when(runner.runOne(anyString(), any(), any(), eq("target-task"), isNull(), any(RunnerClaimBudget.class)))
                .thenAnswer(invocation -> {
                    RunnerClaimBudget budget = invocation.getArgument(5);
                    if (!budget.tryAcquire()) {
                        return null;
                    }
                    calls.incrementAndGet();
                    executionEntered.countDown();
                    assertThat(releaseExecution.await(3, TimeUnit.SECONDS)).isTrue();
                    return null;
                });

        WorkerExecutionPollingLoop loop = new WorkerExecutionPollingLoop(
                runner, Duration.ofMillis(20), 2,
                Duration.ofSeconds(30), Duration.ofSeconds(10), Duration.ofSeconds(2),
                "target-task", "1");
        loop.start();
        assertThat(executionEntered.await(2, TimeUnit.SECONDS)).isTrue();
        Thread.sleep(150);
        assertThat(calls.get()).isEqualTo(1);
        assertThat(loop.isRunning()).isTrue();
        releaseExecution.countDown();
        loop.stop();

        assertThat(calls.get()).isEqualTo(1);
        assertThat(loop.isRunning()).isFalse();
    }

    @Test
    void emptyClaimsDoNotStopPollingWhenTheBudgetIsConfigured() throws Exception {
        WorkerExecutionRunner runner = mock(WorkerExecutionRunner.class);
        AtomicInteger calls = new AtomicInteger();
        when(runner.runOne(anyString(), any(), any(), isNull(), isNull(), any(RunnerClaimBudget.class)))
                .thenAnswer(invocation -> {
                    calls.incrementAndGet();
                    return null;
                });

        WorkerExecutionPollingLoop loop = new WorkerExecutionPollingLoop(
                runner, Duration.ofMillis(20), 1,
                Duration.ofSeconds(30), Duration.ofSeconds(10), Duration.ofSeconds(1),
                " ", "1");
        loop.start();
        Thread.sleep(180);
        loop.stop();

        assertThat(calls.get()).isGreaterThan(1);
    }

    @Test
    void rejectsNonPositiveClaimBudgetAndOverlongTargetTaskId() {
        WorkerExecutionRunner runner = mock(WorkerExecutionRunner.class);

        assertThatThrownBy(() -> new WorkerExecutionPollingLoop(
                runner, Duration.ofMillis(10), 1,
                Duration.ofSeconds(30), Duration.ofSeconds(10), Duration.ofSeconds(1),
                "", "0"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("RUNNER_MAX_CLAIMS_INVALID");
        assertThatThrownBy(() -> new WorkerExecutionPollingLoop(
                runner, Duration.ofMillis(10), 1,
                Duration.ofSeconds(30), Duration.ofSeconds(10), Duration.ofSeconds(1),
                "t".repeat(65), ""))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("RUNNER_TARGET_TASK_ID_INVALID");
        assertThatThrownBy(() -> new WorkerExecutionPollingLoop(
                runner, Duration.ofMillis(10), 1,
                Duration.ofSeconds(30), Duration.ofSeconds(10), Duration.ofSeconds(1),
                "", "attempt-only", ""))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("RUNNER_TARGET_ATTEMPT_REQUIRES_TASK");
    }

    @Test
    void claimExceptionStopsFurtherClaimAttempts() throws Exception {
        WorkerExecutionClaimRepository claims = mock(WorkerExecutionClaimRepository.class);
        when(claims.claimNext(startsWith("worker-runtime-"), eq(Duration.ofSeconds(30))))
                .thenThrow(new org.springframework.transaction.TransactionSystemException("commit uncertain"));
        WorkerExecutionRunner runner = new WorkerExecutionRunner(
                claims,
                mock(ExecutionRegistrationSnapshotLoader.class),
                mock(WorkerExecutorRegistry.class),
                mock(IngestionRawPayloadResolver.class),
                mock(com.mtx.dataplatform.workerruntime.execution.ods.OdsRowInputResolver.class),
                mock(com.mtx.dataplatform.workerruntime.execution.dws.DwsWindowInputResolver.class),
                mock(com.mtx.dataplatform.workerruntime.execution.transform.DataTransformInputResolver.class),
                mock(ClaimAwareExecutionResultService.class));
        WorkerExecutionPollingLoop loop = new WorkerExecutionPollingLoop(
                runner, Duration.ofMillis(30), 1,
                Duration.ofSeconds(30), Duration.ofSeconds(10), Duration.ofSeconds(1),
                "", "1");

        loop.start();
        Thread.sleep(200);
        loop.stop();

        verify(claims, times(1)).claimNext(startsWith("worker-runtime-"), eq(Duration.ofSeconds(30)));
    }

    @Test
    void stopBeforeStartIsSafeAndIdempotent() {
        WorkerExecutionPollingLoop loop = new WorkerExecutionPollingLoop(
                mock(WorkerExecutionRunner.class), Duration.ofSeconds(1), 1,
                Duration.ofSeconds(30), Duration.ofSeconds(10), Duration.ofSeconds(1));

        loop.stop();
        loop.stop();

        assertThat(loop.isRunning()).isFalse();
    }
}
