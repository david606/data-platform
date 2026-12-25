package com.mtx.dataplatform.contracts;

import java.util.List;

/** 由 Task Control 传递给 Worker Runtime 的不可变执行授权。 */
public record TaskExecutionRequestedPayload(
        String taskId, String attemptId, long fencingToken, String taskType,
        String pipelineId, String pipelineVersion,
        List<ImmutableReference> inputRefs, List<ImmutableReference> resourceRefs) {
    /** 绑定到某一个不可变版本的不透明逻辑引用。 */
    public record ImmutableReference(String ref, String version) {}
}
