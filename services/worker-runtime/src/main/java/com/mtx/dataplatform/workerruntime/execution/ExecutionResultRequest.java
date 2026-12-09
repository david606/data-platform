package com.mtx.dataplatform.workerruntime.execution;

/**
 * <pre>
 * Worker 执行结果提交请求
 * 用途：描述 Worker 对一次 Task Attempt 的执行结果报告。
 * 1. fencingToken 用于 Task Control 后续校验 Attempt 是否仍然有效。
 * 2. 成功结果必须携带输出 Manifest 引用和 SHA-256 摘要；失败结果携带安全失败分类。
 * 3. 请求只报告执行事实，不授予 Task 状态变更或 Dataset 发布权限。
 * </pre>
 */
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
