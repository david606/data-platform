package com.mtx.dataplatform.contracts;

/**
 * Payload shared by task.execution.succeeded and task.execution.failed events.
 * The event type determines which terminal outcome is being reported.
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
