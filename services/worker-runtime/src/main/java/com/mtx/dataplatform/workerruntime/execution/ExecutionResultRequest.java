package com.mtx.dataplatform.workerruntime.execution;

/** Request accepted by the internal execution simulator; it reports facts but grants no task authority. */
public record ExecutionResultRequest(
        long fencingToken,
        String outcome,
        String outputManifestRef,
        String resultDigest,
        String failureCategory,
        String safeErrorCode,
        String correlationId,
        String causationId) {
}
