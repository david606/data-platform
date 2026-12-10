package com.mtx.dataplatform.workerruntime.execution.executor;

import com.mtx.dataplatform.workerruntime.execution.ExecutionRegistrationSnapshotLoader.ExecutionSnapshot;

/**
 * Extension boundary for task-specific execution.
 *
 * Implementations receive only the immutable, already-fenced Registration snapshot.
 * They do not receive Claim credentials, repositories, database connections, output
 * writers, or publication controls. The Runner remains responsible for Claim lifecycle,
 * output isolation, and the Claim-aware result transaction.
 */
public interface WorkerExecutor {

    /** Exact task type this implementation can execute. */
    String taskType();

    /** Executes the supplied immutable authorization snapshot and returns a reportable fact. */
    WorkerExecutionResult execute(ExecutionSnapshot snapshot);
}
