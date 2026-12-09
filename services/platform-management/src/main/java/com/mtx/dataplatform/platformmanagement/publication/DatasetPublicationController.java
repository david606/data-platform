package com.mtx.dataplatform.platformmanagement.publication;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * <pre>
 * Dataset Publication 内部提交接口
 * 用途：接收已准备完成的 Publication 提交命令，并返回原子发布结果。
 * 1. 该接口只负责触发控制面最终提交，不创建 Intent、Manifest 或 Validation。
 * 2. Pointer Revision 冲突映射为 HTTP 409；无效或不存在的 Publication 按请求错误映射。
 * 3. 本接口仅供内部服务调用，不应暴露到公网或公共 Gateway 路由。
 * </pre>
 */
@RestController
@RequestMapping("/internal/publications")
/**
 * <pre>
 * Dataset Publication 内部提交接口
 * 用途：接收已准备完成的 Publication 提交命令，并返回原子发布结果。
 * 1. 该接口只负责触发控制面最终提交，不创建 Intent、Manifest 或 Validation。
 * 2. Pointer Revision 冲突映射为 HTTP 409；无效或不存在的 Publication 按请求错误映射。
 * 3. 本接口仅供内部服务调用，不应暴露到公网或公共 Gateway 路由。
 * </pre>
 */
public class DatasetPublicationController {

    private final DatasetPublicationService publicationService;

    public DatasetPublicationController(DatasetPublicationService publicationService) {
        this.publicationService = publicationService;
    }

    @PostMapping("/{publicationId}/publish")
    /**
     * <pre>
     * 提交指定 Publication。
 * 用途：说明该功能的职责及其关键约束。
     * 只有预先完成校验并进入 PREPARED 的 Publication 才能进入最终提交事务。
     * </pre>
     */
    public PublishResponse publish(@PathVariable String publicationId) {
        DatasetPublicationService.PublishResult result = publicationService.publish(publicationId);
        return new PublishResponse(
                result.publicationId(),
                result.datasetId(),
                result.datasetVersionId(),
                result.pointerRevision(),
                result.committedAt()
        );
    }

    @ExceptionHandler(IllegalArgumentException.class)
    /**
     * <pre>
     * 将 Publication 不存在或状态非法映射为 HTTP 错误响应。
 * 用途：说明该功能的职责及其关键约束。
     * </pre>
     */
    public ResponseEntity<ApiError> handleNotFoundOrInvalid(IllegalArgumentException exception) {
        HttpStatus status = "Publication not found".equals(exception.getMessage())
                ? HttpStatus.NOT_FOUND : HttpStatus.BAD_REQUEST;
        return ResponseEntity.status(status).body(new ApiError("INVALID_PUBLICATION", exception.getMessage()));
    }

    @ExceptionHandler(DatasetPublicationService.PointerRevisionConflictException.class)
    /**
     * <pre>
     * 将 Published Pointer Revision 冲突映射为 HTTP 409。
     * 调用方必须重新核对发布条件，不得使用冲突诊断值自动覆盖 Pointer。
     * </pre>
     */
    public ResponseEntity<ApiError> handlePointerConflict(
            DatasetPublicationService.PointerRevisionConflictException exception
    ) {
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(new ApiError("POINTER_REVISION_CONFLICT", exception.getMessage()));
    }

    /**
     * <pre>
     * Publication 提交响应
     * 用途：返回已提交 Publication、Dataset Version、Pointer Revision 和提交时间。
     * </pre>
     */
    public record PublishResponse(
            String publicationId,
            String datasetId,
            String datasetVersionId,
            long pointerRevision,
            java.time.LocalDateTime committedAt
    ) {
    }

    /**
     * <pre>
     * Publication 接口错误响应
     * 用途：向内部调用方返回错误码和诊断信息。
     * </pre>
     */
    public record ApiError(String code, String message) {
    }
}
