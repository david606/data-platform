package com.mtx.dataplatform.contracts;

import java.time.LocalDateTime;

/**
 * <pre>
 * 主题：Task Control 已接受执行结果契约
 * 用途：在 Task Control 与 Publication Control 之间传递权威执行结果事实。
 * 1. 身份由 Task、Attempt、Fencing Token 和 Event ID 共同确定。
 * 2. outcome 保留 SUCCEEDED/FAILED 原始语义，调用方不得把 FAILED 当作发布成功。
 * 3. outputManifestRef 与 resultDigest 仅描述 Worker 输出，不代表 Manifest 已注册或通过 Validation。
 * 4. acceptedAt 仅用于审计和排查，不作为跨服务排序或一致性依据。
 * </pre>
 */
public record AcceptedExecutionResult(
        String taskId,
        String attemptId,
        long fencingToken,
        String eventId,
        String outcome,
        String outputManifestRef,
        String resultDigest,
        String failureCategory,
        String safeErrorCode,
        LocalDateTime acceptedAt
) {
}
