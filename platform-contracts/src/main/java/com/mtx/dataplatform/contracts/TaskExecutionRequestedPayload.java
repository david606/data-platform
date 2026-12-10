package com.mtx.dataplatform.contracts;

import java.util.List;

/** Immutable execution authorization passed from Task Control to Worker Runtime. */
public record TaskExecutionRequestedPayload(
        String taskId, String attemptId, long fencingToken, String taskType,
        String pipelineId, String pipelineVersion,
        List<ImmutableReference> inputRefs, List<ImmutableReference> resourceRefs) {
    /** Opaque logical reference pinned to one immutable version. */
    public record ImmutableReference(String ref, String version) {}
}
