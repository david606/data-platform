package com.mtx.dataplatform.workerruntime.execution.executor;

import com.mtx.dataplatform.workerruntime.execution.ExecutionRegistrationSnapshotLoader.ExecutionSnapshot;

import java.util.List;

/** 不可变的执行视图：授权快照，以及在进入 Executor 之前已校验过的输入。 */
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
