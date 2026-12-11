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
public class DatasetPublicationController {

    private final DatasetPublicationService publicationService;

    /**
     * <pre>
     * 构造 Publication 控制器
     * 用途：注入最终提交服务，由控制器负责 HTTP 请求适配而非发布事务编排。
     * </pre>
     */
    public DatasetPublicationController(DatasetPublicationService publicationService) {
        this.publicationService = publicationService;
    }

    /**
     * <pre>
     * 提交指定 Publication
     * 用途：调用发布服务提交指定 Publication，并返回控制面原子提交结果。
     * 1. 只有预先完成校验并进入 PREPARED 的 Publication 才能进入最终提交事务。
     * 2. 控制器不创建 Manifest、Validation 或 Dataset Version。
     * </pre>
     */
    /**
     * <pre>
     * 查询 Publication 提交事实
     * 用途：允许调用方在提交请求超时后按 publicationId 查询数据库中的持久化状态。
     * 该接口只读，不会自动重试发布或改变状态。
     * </pre>
     */
    @org.springframework.web.bind.annotation.GetMapping("/{publicationId}")
    public DatasetPublicationService.PublicationStatus getStatus(@PathVariable String publicationId) {
        return publicationService.getStatus(publicationId);
    }

    /**
     * <pre>
     * 只读对账 Publication 持久化事实
     * 用途：提供崩溃恢复诊断，不触发恢复或状态迁移。
     * </pre>
     */
    @org.springframework.web.bind.annotation.GetMapping("/{publicationId}/reconciliation")
    public DatasetPublicationService.PublicationReconciliation reconcile(@PathVariable String publicationId) {
        return publicationService.reconcile(publicationId);
    }

    @PostMapping("/{publicationId}/publish")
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

    /**
     * <pre>
     * 处理 Publication 不存在或状态非法
     * 用途：将资源不存在映射为 HTTP 404，将其他请求参数或状态错误映射为 HTTP 400。
     * </pre>
     */
    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<ApiError> handleNotFoundOrInvalid(IllegalArgumentException exception) {
        HttpStatus status = "Publication not found".equals(exception.getMessage())
                ? HttpStatus.NOT_FOUND : HttpStatus.BAD_REQUEST;
        return ResponseEntity.status(status).body(new ApiError("INVALID_PUBLICATION", exception.getMessage()));
    }

    /**
     * <pre>
     * 处理 Published Pointer Revision 冲突
     * 用途：将并发发布条件失效映射为 HTTP 409，要求调用方重新核对发布前置条件。
     * 不允许使用冲突诊断值自动覆盖当前 Pointer。
     * </pre>
     */
    @ExceptionHandler(DatasetPublicationService.PointerRevisionConflictException.class)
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
