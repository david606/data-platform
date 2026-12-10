package com.mtx.dataplatform.workerruntime.execution.executor;

import java.nio.charset.StandardCharsets;

/**
 * Executor output is data, not an authorization to persist, publish, or change Task state.
 * The Runner translates this value into the existing Claim-aware result request.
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
