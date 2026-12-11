package com.mtx.dataplatform.platformmanagement.publication;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * <pre>
 * Write Intent 内部创建接口
 * 用途：接收发布意图命令，并返回已绑定 Accepted Result 的 Write Intent。
 * 1. 创建前必须由 Publication Control 向 Task Control 核验成功执行结果。
 * 2. 接口只创建 OPEN Intent，不直接注册 Manifest、执行 Validation 或发布 Dataset。
 * 3. 本接口仅供内部服务调用，不应暴露到公网或公共 Gateway 路由。
 * </pre>
 */
@RestController
@RequestMapping("/internal/write-intents")
public class WriteIntentController {

    private final WriteIntentService writeIntentService;

    /**
     * <pre>
     * 构造 Write Intent 控制器
     * 用途：注入创建服务，控制器只负责请求转换和 HTTP 错误映射。
     * </pre>
     */
    public WriteIntentController(WriteIntentService writeIntentService) {
        this.writeIntentService = writeIntentService;
    }

    /**
     * <pre>
     * 创建或幂等返回 Write Intent
     * 用途：将 HTTP 请求映射为创建命令，调用服务层完成 Accepted Result 核验和幂等创建。
     * 相同幂等键但请求内容不同，或同一 Task Attempt 已绑定其他 Intent 时返回冲突。
     * </pre>
     */
    @PostMapping
    public CreateWriteIntentResponse create(@RequestBody CreateWriteIntentRequest request) {
        WriteIntentService.WriteIntentResult result = writeIntentService.create(
                new WriteIntentService.CreateWriteIntentCommand(
                        request.datasetId(),
                        request.taskId(),
                        request.attemptId(),
                        request.fencingToken(),
                        request.eventId(),
                        request.callerScope(),
                        request.idempotencyKey(),
                        request.pipelineId(),
                        request.pipelineVersion(),
                        request.inputManifestRef(),
                        request.inputManifestDigest(),
                        request.contractId(),
                        request.contractVersion(),
                        request.outputSchemaVersion(),
                        request.contractDigest(),
                        request.actorId()
                )
        );
        return new CreateWriteIntentResponse(
                result.writeIntentId(),
                result.datasetId(),
                result.taskId(),
                result.attemptId(),
                result.fencingToken(),
                result.acceptedEventId(),
                result.expectedPointerRevision(),
                result.expectedDatasetVersionId(),
                result.status(),
                result.createdAt()
        );
    }

    /**
     * <pre>
     * 处理 Write Intent 请求参数错误
     * 用途：将字段缺失或格式错误映射为 HTTP 400。
     * </pre>
     */
    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<ApiError> handleInvalidRequest(IllegalArgumentException exception) {
        return ResponseEntity.badRequest().body(new ApiError("INVALID_WRITE_INTENT", exception.getMessage()));
    }

    /**
     * <pre>
     * 处理 Accepted Result 不存在
     * 用途：将 Task Control 未找到精确执行凭证映射为 HTTP 409，阻止创建发布意图。
     * </pre>
     */
    @ExceptionHandler(WriteIntentService.AcceptedExecutionResultNotFoundException.class)
    public ResponseEntity<ApiError> handleAcceptedResultNotFound(
            WriteIntentService.AcceptedExecutionResultNotFoundException exception
    ) {
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(new ApiError("EXECUTION_RESULT_NOT_ACCEPTED", exception.getMessage()));
    }

    /**
     * <pre>
     * 处理 Write Intent 业务冲突
     * 用途：将执行结果状态不符、幂等键冲突和执行身份冲突统一映射为 HTTP 409。
     * </pre>
     */
    @ExceptionHandler({
            WriteIntentService.ExecutionResultNotSucceededException.class,
            WriteIntentService.IdempotencyConflictException.class,
            WriteIntentService.ExecutionIdentityConflictException.class
    })
    public ResponseEntity<ApiError> handleConflict(RuntimeException exception) {
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(new ApiError("WRITE_INTENT_CONFLICT", exception.getMessage()));
    }

    /**
     * <pre>
     * Write Intent 创建请求
     * 用途：携带 Dataset、执行身份、幂等信息及管道输入契约。
     * 1. Task、Attempt、Fencing Token、Event ID 必须对应 Task Control 已接受结果。
     * 2. 请求不允许指定 Worker 输出引用；输出引用和摘要以 Task Control Accepted Result 为准。
     * </pre>
     */
    public record CreateWriteIntentRequest(
            String datasetId,
            String taskId,
            String attemptId,
            long fencingToken,
            String eventId,
            String callerScope,
            String idempotencyKey,
            String pipelineId,
            String pipelineVersion,
            String inputManifestRef,
            String inputManifestDigest,
            String contractId,
            String contractVersion,
            String outputSchemaVersion,
            String contractDigest,
            String actorId
    ) {
    }

    /**
     * <pre>
     * Write Intent 创建响应
     * 用途：返回已持久化 Intent 的身份、预期 Pointer 快照和当前状态。
     * </pre>
     */
    public record CreateWriteIntentResponse(
            String writeIntentId,
            String datasetId,
            String taskId,
            String attemptId,
            long fencingToken,
            String acceptedEventId,
            long expectedPointerRevision,
            String expectedDatasetVersionId,
            String status,
            java.time.LocalDateTime createdAt
    ) {
    }

    /**
     * <pre>
     * Write Intent 接口错误响应
     * 用途：向内部调用方返回稳定错误码和诊断信息。
     * </pre>
     */
    public record ApiError(String code, String message) {
    }
}
