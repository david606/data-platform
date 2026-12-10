package com.mtx.dataplatform.workerruntime.execution;

/**
 * <pre>
 * Worker 执行结果提交请求
 * 用途：描述模拟 Executor 对一次 Task Attempt 的执行结果报告。
 * 1. fencingToken 用于 Task Control 后续校验 Attempt 是否仍然有效。
 * 2. 成功请求只提供模拟执行输出内容；Manifest 引用和摘要必须由 Worker Runtime 生成。
 * 3. 失败结果携带安全失败分类，不创建输出对象或 Manifest。
 * 4. 请求只报告执行事实，不授予 Task 状态变更或 Dataset 发布权限。
 * </pre>
 */
public record ExecutionResultRequest(
        long fencingToken,
        String outcome,
        String outputContent,
        String failureCategory,
        String safeErrorCode,
        String correlationId,
        String causationId) {
}
