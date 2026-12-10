package com.mtx.dataplatform.workerruntime.execution;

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
    void stopBeforeStartIsSafeAndIdempotent() {
        WorkerExecutionPollingLoop loop = new WorkerExecutionPollingLoop(
                mock(WorkerExecutionRunner.class), Duration.ofSeconds(1), 1,
                Duration.ofSeconds(30), Duration.ofSeconds(10), Duration.ofSeconds(1));

        loop.stop();
        loop.stop();

        assertThat(loop.isRunning()).isFalse();
    }
}
