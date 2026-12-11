package com.mtx.dataplatform.platformmanagement.publication;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * <pre>
 * Dataset Publication 准备接口
 * 用途：接收已通过 Validation 的 Write Intent 发布准备命令。
 * 该接口只创建 PREPARED 候选版本和 Publication，不执行最终 Pointer 切换。
 * 仅供内部服务调用，不应暴露到公网或公共 Gateway 路由。
 * </pre>
 */
@RestController
@RequestMapping("/internal/write-intents")
public class DatasetPublicationPreparationController {

    private final DatasetPublicationPreparationService preparationService;

    public DatasetPublicationPreparationController(
            DatasetPublicationPreparationService preparationService
    ) {
        this.preparationService = preparationService;
    }

    @PostMapping("/{writeIntentId}/prepare-publication")
    public DatasetPublicationPreparationService.PreparationResult prepare(
            @PathVariable String writeIntentId,
            @RequestBody PreparePublicationRequest request
    ) {
        return preparationService.prepare(writeIntentId, request.actorId());
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<ApiError> handleNotFoundOrInvalid(IllegalArgumentException exception) {
        HttpStatus status = "Write Intent not found".equals(exception.getMessage())
                ? HttpStatus.NOT_FOUND : HttpStatus.BAD_REQUEST;
        return ResponseEntity.status(status)
                .body(new ApiError("INVALID_PUBLICATION_PREPARATION", exception.getMessage()));
    }

    @ExceptionHandler(IllegalStateException.class)
    public ResponseEntity<ApiError> handlePreparationConflict(IllegalStateException exception) {
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(new ApiError("PUBLICATION_PRECONDITION_FAILED", exception.getMessage()));
    }

    public record PreparePublicationRequest(String actorId) { }

    public record ApiError(String code, String message) { }
}
