package com.mtx.dataplatform.workerruntime.execution.executor;

/**
 * 面向任务类型化执行的扩展边界。
 *
 * Executor 拿到的是不可变的授权快照，以及已校验过的只读输入字节。
 * 它们拿不到 Claim 凭据、仓储、数据库连接、输出 Writer 或发布控制权。
 */
public interface WorkerExecutor {

    /** 本实现能够执行的精确任务类型。 */
    String taskType();

    /** 只有在 Runner 已解析并校验完全部声明的输入之后才会执行。 */
    WorkerExecutionResult execute(WorkerExecutionContext context);
}
