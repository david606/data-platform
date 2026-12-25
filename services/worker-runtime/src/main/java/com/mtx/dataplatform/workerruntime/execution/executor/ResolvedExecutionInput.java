package com.mtx.dataplatform.workerruntime.execution.executor;

/**
 * 一份不可变输入的防御性副本；该输入的引用与内容摘要已在执行之前由 Runner 的可信
 * 输入解析器校验过。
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
