package com.mtx.dataplatform.platformmanagement.publication.pointer;

import com.mtx.dataplatform.contracts.PublishedDatasetSnapshot;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * <pre>
 * Published Dataset Version 内部解析接口
 * 用途：为 Data Service 提供 Pointer 当前指向的不可变 Dataset Version 与 Manifest 成员快照。
 * 该接口只读，不提供 SQL、不触碰 Doris，也不允许调用方指定 Version/Manifest。
 * </pre>
 */
@RestController
@RequestMapping("/internal/datasets")
public class PublishedDatasetVersionController {

    private final PublishedDatasetVersionResolver resolver;

    public PublishedDatasetVersionController(PublishedDatasetVersionResolver resolver) {
        this.resolver = resolver;
    }

    @GetMapping("/{datasetId}/published-version")
    public PublishedDatasetSnapshot resolve(@PathVariable String datasetId) {
        return resolver.resolve(datasetId);
    }

    @ExceptionHandler(PublishedDatasetVersionResolver.DatasetNotPublishedException.class)
    public ResponseEntity<ApiError> handleNotPublished(
            PublishedDatasetVersionResolver.DatasetNotPublishedException exception
    ) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND)
                .body(new ApiError("DATASET_NOT_PUBLISHED", exception.getMessage()));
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
