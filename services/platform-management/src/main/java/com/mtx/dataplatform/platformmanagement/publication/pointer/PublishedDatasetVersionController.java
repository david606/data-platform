package com.mtx.dataplatform.platformmanagement.publication.pointer;

import com.mtx.dataplatform.contracts.PublishedDatasetSnapshot;
import com.mtx.dataplatform.contracts.PublishedDatasetVersionIdList;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * <pre>
 * Published Dataset Version 内部解析接口
 * 用途：为 Data Service 提供不可变 Dataset Version 与 Manifest 成员快照。
 * 1. 不提供 SQL、不触碰 Doris。
 * 2. 默认（不传 datasetVersionId）返回 Pointer 当前指向的版本，行为与既有实现完全一致。
 * 3. 显式传 datasetVersionId 时只解析该历史已发布版本；不存在、未发布、跨 Dataset 或缺 Manifest 均明确失败，
 *    绝不回退到 Pointer 当前版本。
 * </pre>
 */
@RestController
@RequestMapping("/internal/datasets")
public class PublishedDatasetVersionController {

    private final PublishedDatasetVersionResolver resolver;

    public PublishedDatasetVersionController(PublishedDatasetVersionResolver resolver) {
        this.resolver = resolver;
    }

    /**
     * 解析已发布版本快照。省略 {@code datasetVersionId} 时保持原有 Pointer 语义。
     */
    @GetMapping("/{datasetId}/published-version-ids")
    public PublishedDatasetVersionIdList listPublishedVersionIds(@PathVariable String datasetId) {
        return resolver.listPublishedVersionIds(datasetId);
    }

    @GetMapping("/{datasetId}/published-version")
    public PublishedDatasetSnapshot resolve(
            @PathVariable String datasetId,
            @RequestParam(name = "datasetVersionId", required = false) String datasetVersionId
    ) {
        if (datasetVersionId == null || datasetVersionId.isBlank()) {
            return resolver.resolve(datasetId);
        }
        return resolver.resolveVersion(datasetId, datasetVersionId);
    }

    @ExceptionHandler(PublishedDatasetVersionResolver.DatasetNotPublishedException.class)
    public ResponseEntity<ApiError> handleNotPublished(
            PublishedDatasetVersionResolver.DatasetNotPublishedException exception
    ) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND)
                .body(new ApiError("DATASET_NOT_PUBLISHED", exception.getMessage()));
    }

    @ExceptionHandler(PublishedDatasetVersionResolver.DatasetVersionNotFoundException.class)
    public ResponseEntity<ApiError> handleVersionNotFound(
            PublishedDatasetVersionResolver.DatasetVersionNotFoundException exception
    ) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND)
                .body(new ApiError("DATASET_VERSION_NOT_FOUND", exception.getMessage()));
    }

    @ExceptionHandler(PublishedDatasetVersionResolver.DatasetVersionNotPublishedException.class)
    public ResponseEntity<ApiError> handleVersionNotPublished(
            PublishedDatasetVersionResolver.DatasetVersionNotPublishedException exception
    ) {
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(new ApiError("DATASET_VERSION_NOT_PUBLISHED", exception.getMessage()));
    }

    @ExceptionHandler(PublishedDatasetVersionResolver.DatasetVersionManifestException.class)
    public ResponseEntity<ApiError> handleVersionManifest(
            PublishedDatasetVersionResolver.DatasetVersionManifestException exception
    ) {
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(new ApiError("DATASET_VERSION_MANIFEST_INCONSISTENT", exception.getMessage()));
    }

    @ExceptionHandler(PublishedDatasetVersionResolver.PublishedPointerInvariantViolationException.class)
    public ResponseEntity<ApiError> handleInvariantViolation(
            PublishedDatasetVersionResolver.PublishedPointerInvariantViolationException exception
    ) {
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(new ApiError("PUBLISHED_POINTER_INVARIANT_VIOLATION", exception.getMessage()));
    }

    public record ApiError(String code, String message) { }
}
