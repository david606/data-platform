package com.mtx.dataplatform.workerruntime.execution.executor;

import com.mtx.dataplatform.workerruntime.execution.ExecutionRegistrationSnapshotLoader.ExecutionSnapshot;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Resolves one executor by the immutable task type in the Registration snapshot.
 *
 * The first version deliberately uses Spring's normal bean composition rather than
 * dynamic class loading. Adding an implementation is an extension operation; duplicate
 * task-type ownership fails application startup instead of selecting an arbitrary bean.
 */
@Component
public class WorkerExecutorRegistry {
    private final Map<String, WorkerExecutor> executorsByTaskType;

    public WorkerExecutorRegistry(List<WorkerExecutor> executors) {
        Map<String, WorkerExecutor> indexed = new LinkedHashMap<>();
        for (WorkerExecutor executor : executors) {
            if (executor == null || executor.taskType() == null
                    || !executor.taskType().matches("[A-Z][A-Z0-9_]{0,63}")) {
                throw new IllegalStateException("INVALID_WORKER_EXECUTOR_TASK_TYPE");
            }
            WorkerExecutor previous = indexed.putIfAbsent(executor.taskType(), executor);
            if (previous != null) {
                throw new IllegalStateException(
                        "DUPLICATE_WORKER_EXECUTOR_TASK_TYPE:" + executor.taskType());
            }
        }
        this.executorsByTaskType = Map.copyOf(indexed);
    }

    public WorkerExecutor resolve(ExecutionSnapshot snapshot) {
        if (snapshot == null) {
            throw new IllegalArgumentException("EXECUTION_SNAPSHOT_REQUIRED");
        }
        return resolve(snapshot.taskType());
    }

    public WorkerExecutor resolve(String taskType) {
        if (taskType == null || taskType.isBlank()) {
            throw new IllegalArgumentException("EXECUTOR_TASK_TYPE_REQUIRED");
        }
        WorkerExecutor executor = executorsByTaskType.get(taskType);
        if (executor == null) {
            throw new UnsupportedTaskTypeException(taskType);
        }
        return executor;
    }

    public static class UnsupportedTaskTypeException extends RuntimeException {
        public UnsupportedTaskTypeException(String taskType) {
            super("WORKER_EXECUTOR_NOT_FOUND:" + taskType);
        }
    }
}
