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
 * 2. 接口只创建 READY_TO_PUBLISH Intent，不直接注册 Manifest 或发布 Dataset。
 * 3. 本接口仅供内部服务调用，不应暴露到公网或公共 Gateway 路由。
 * </pre>
 */
@RestController
@RequestMapping("/internal/write-intents")
public class WriteIntentController {

    private final WriteIntentService writeIntentService;

    public WriteIntentController(WriteIntentService writeIntentService) {
        this.writeIntentService = writeIntentService;
    }

    /**
     * <pre>
     * 创建或幂等返回 Write Intent。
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

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<ApiError> handleInvalidRequest(IllegalArgumentException exception) {
        return ResponseEntity.badRequest().body(new ApiError("INVALID_WRITE_INTENT", exception.getMessage()));
    }

    @ExceptionHandler(WriteIntentService.AcceptedExecutionResultNotFoundException.class)
    public ResponseEntity<ApiError> handleAcceptedResultNotFound(
            WriteIntentService.AcceptedExecutionResultNotFoundException exception
    ) {
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(new ApiError("EXECUTION_RESULT_NOT_ACCEPTED", exception.getMessage()));
    }

    @ExceptionHandler({
            WriteIntentService.ExecutionResultNotSucceededException.class,
            WriteIntentService.IdempotencyConflictException.class,
            WriteIntentService.ExecutionIdentityConflictException.class
    })
    public ResponseEntity<ApiError> handleConflict(RuntimeException exception) {
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(new ApiError("WRITE_INTENT_CONFLICT", exception.getMessage()));
    }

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
            String actorId
    ) {
    }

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

    public record ApiError(String code, String message) {
    }
}
