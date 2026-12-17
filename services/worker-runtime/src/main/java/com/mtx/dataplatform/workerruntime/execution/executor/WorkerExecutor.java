package com.mtx.dataplatform.workerruntime.execution.executor;

/**
 * Extension boundary for task-specific execution.
 *
 * Executors receive the immutable authorization snapshot together with verified,
 * read-only input bytes. They do not receive Claim credentials, repositories,
 * database connections, output writers, or publication controls.
 */
public interface WorkerExecutor {

    /** Exact task type this implementation can execute. */
    String taskType();

    /** Executes only after the Runner has resolved and verified all declared inputs. */
    WorkerExecutionResult execute(WorkerExecutionContext context);
}
