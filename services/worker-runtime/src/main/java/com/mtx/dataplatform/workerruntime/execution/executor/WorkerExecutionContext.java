package com.mtx.dataplatform.workerruntime.execution.executor;

import com.mtx.dataplatform.workerruntime.execution.ExecutionRegistrationSnapshotLoader.ExecutionSnapshot;

import java.util.List;

/** Immutable execution view: authorization snapshot plus inputs verified before Executor entry. */
public record WorkerExecutionContext(
        ExecutionSnapshot snapshot,
        List<ResolvedExecutionInput> inputs) {
    public WorkerExecutionContext {
        if (snapshot == null || inputs == null || inputs.stream().anyMatch(input -> input == null)) {
            throw new IllegalArgumentException("INVALID_WORKER_EXECUTION_CONTEXT");
        }
        inputs = List.copyOf(inputs);
    }
}
