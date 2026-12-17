package com.mtx.dataplatform.workerruntime.execution.executor;

/**
 * A defensive copy of one immutable input whose reference and content digest were verified
 * by the Runner's trusted input resolver before execution.
 */
public record ResolvedExecutionInput(String ref, String version, String contentType, byte[] content) {
    public ResolvedExecutionInput {
        if (ref == null || ref.isBlank() || version == null || version.isBlank()
                || contentType == null || contentType.isBlank() || content == null) {
            throw new IllegalArgumentException("INVALID_RESOLVED_EXECUTION_INPUT");
        }
        content = content.clone();
    }

    @Override
    public byte[] content() {
        return content.clone();
    }
}
