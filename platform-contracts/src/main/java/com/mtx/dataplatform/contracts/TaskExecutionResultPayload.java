package com.mtx.dataplatform.contracts;

/**
 * <pre>
 * Task Execution Result 事件载荷
 * 用途：承载 task.execution.succeeded 与 task.execution.failed 共用的执行结果字段。
 * 1. 具体终态由 Envelope 的 eventType 决定，不由 Payload 自行推断。
 * 2. 成功结果要求 outputManifestRef 和 resultDigest；失败结果要求 failureCategory 和 safeErrorCode。
 * 3. Task、Attempt 和 Fencing Token 用于 Task Control 判定结果是否仍然有效。
 * </pre>
 */
public record TaskExecutionResultPayload(
        String taskId,
        String attemptId,
        long fencingToken,
        String outputManifestRef,
        String resultDigest,
        String failureCategory,
        String safeErrorCode) {
}
