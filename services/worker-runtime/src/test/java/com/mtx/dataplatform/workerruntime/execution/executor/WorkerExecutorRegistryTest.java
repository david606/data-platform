package com.mtx.dataplatform.workerruntime.execution.executor;

import com.mtx.dataplatform.workerruntime.execution.ExecutionRegistrationSnapshotLoader.ExecutionSnapshot;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class WorkerExecutorRegistryTest {

    @Test
    void resolvesExecutorByExactTaskTypeWithoutRunnerSpecificBranches() {
        WorkerExecutor executor = new StubExecutor("PIPELINE_EXECUTION");
        WorkerExecutorRegistry registry = new WorkerExecutorRegistry(List.of(executor));

        assertThat(registry.resolve("PIPELINE_EXECUTION")).isSameAs(executor);
        assertThat(registry.taskTypes()).containsExactly("PIPELINE_EXECUTION");
        assertThatThrownBy(() -> registry.resolve("UNKNOWN_TASK"))
                .isInstanceOf(WorkerExecutorRegistry.UnsupportedTaskTypeException.class)
                .hasMessage("WORKER_EXECUTOR_NOT_FOUND:UNKNOWN_TASK");
    }

    @Test
    void exposesBeanOwnerForEachTaskTypeSoConflictsAreDiagnosable() {
        WorkerExecutor executor = new StubExecutor("PAYMENT_OBSERVATION");
        WorkerExecutorRegistry registry = new WorkerExecutorRegistry(
                new java.util.LinkedHashMap<>(java.util.Map.of("paymentObservationExecutor", executor)));

        assertThat(registry.ownerOf("PAYMENT_OBSERVATION")).isEqualTo("paymentObservationExecutor");
        assertThat(registry.ownerOf("UNKNOWN_TASK")).isNull();
    }

    @Test
    void rejectsDuplicateTaskTypeInsteadOfSelectingAnArbitraryExecutor() {
        assertThatThrownBy(() -> new WorkerExecutorRegistry(List.of(
                new StubExecutor("PIPELINE_EXECUTION"),
                new StubExecutor("PIPELINE_EXECUTION"))))
                .isInstanceOf(IllegalStateException.class)
                // 保留既有前缀，同时补充归属与修复指引，避免只看到错误码无法定位配置。
                .hasMessageStartingWith("DUPLICATE_WORKER_EXECUTOR_TASK_TYPE:PIPELINE_EXECUTION")
                .hasMessageContaining("worker-runtime.executor.mock.enabled");
    }

    @Test
    void executorCanBlockUnderTestControlAndRegistryDoesNotCreateExecutionThreads() throws Exception {
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        WorkerExecutor blocking = new WorkerExecutor() {
            @Override
            public String taskType() {
                return "PIPELINE_EXECUTION";
            }

            @Override
            public WorkerExecutionResult execute(WorkerExecutionContext context) {
                started.countDown();
                try {
                    if (!release.await(3, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("TEST_EXECUTOR_RELEASE_TIMEOUT");
                    }
                    return WorkerExecutionResult.succeeded("released");
                } catch (InterruptedException exception) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException("TEST_EXECUTOR_INTERRUPTED", exception);
                }
            }
        };
        WorkerExecutorRegistry registry = new WorkerExecutorRegistry(List.of(blocking));
        FutureTask<WorkerExecutionResult> invocation = new FutureTask<>(
                () -> registry.resolve("PIPELINE_EXECUTION").execute(new WorkerExecutionContext(snapshot(), List.of())));
        Thread caller = new Thread(invocation, "test-runner-caller");
        caller.start();

        try {
            assertThat(started.await(1, TimeUnit.SECONDS)).isTrue();
            assertThat(invocation.isDone()).isFalse();
        } finally {
            release.countDown();
        }

        assertThat(invocation.get(2, TimeUnit.SECONDS).outputContent()).isEqualTo("released");
    }

    private static ExecutionSnapshot snapshot() {
        return new ExecutionSnapshot(1, "event-1", Instant.parse("2026-12-10T00:00:00Z"),
                "task-1", "attempt-1", 1, "PIPELINE_EXECUTION", "pipeline-1", "v1",
                List.of(new com.mtx.dataplatform.contracts.TaskExecutionRequestedPayload.ImmutableReference(
                        "ingestion-record/00000000-0000-0000-0000-000000000001/raw-payload",
                        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa")),
                List.of());
    }

    private record StubExecutor(String taskType) implements WorkerExecutor {
        @Override
        public WorkerExecutionResult execute(WorkerExecutionContext context) {
            return WorkerExecutionResult.succeeded("stub");
        }
    }
}
