package com.mtx.dataplatform.workerruntime.execution.executor;

import java.nio.charset.StandardCharsets;

/**
 * Executor 的输出只是数据，不是可以持久化、发布或改变 Task 状态的授权。
 * Runner 负责把这个值翻译成既有的、感知 Claim 的结果请求。
 */
public record WorkerExecutionResult(
        Outcome outcome,
        String outputContent,
        String failureCategory,
        String safeErrorCode) {

    private static final int MAX_OUTPUT_BYTES = 10 * 1024 * 1024;

    public WorkerExecutionResult {
        if (outcome == null) {
            throw new IllegalArgumentException("EXECUTOR_OUTCOME_REQUIRED");
        }
        if (outcome == Outcome.SUCCEEDED) {
            if (outputContent == null || outputContent.isBlank()
                    || outputContent.getBytes(StandardCharsets.UTF_8).length > MAX_OUTPUT_BYTES
                    || failureCategory != null || safeErrorCode != null) {
                throw new IllegalArgumentException("INVALID_EXECUTOR_SUCCESS_RESULT");
            }
        } else if (outputContent != null
                || failureCategory == null || !failureCategory.matches("[A-Z][A-Z0-9_]{0,63}")
                || safeErrorCode == null || !safeErrorCode.matches("[A-Z][A-Z0-9_.-]{0,127}")) {
            throw new IllegalArgumentException("INVALID_EXECUTOR_FAILURE_RESULT");
        }
    }

    public static WorkerExecutionResult succeeded(String outputContent) {
        return new WorkerExecutionResult(Outcome.SUCCEEDED, outputContent, null, null);
    }

    public static WorkerExecutionResult failed(String failureCategory, String safeErrorCode) {
        return new WorkerExecutionResult(Outcome.FAILED, null, failureCategory, safeErrorCode);
    }

    public enum Outcome {
        SUCCEEDED,
        FAILED
    }
}
