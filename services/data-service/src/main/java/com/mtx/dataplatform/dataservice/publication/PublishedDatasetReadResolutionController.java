package com.mtx.dataplatform.dataservice.publication;

import com.mtx.dataplatform.contracts.PublishedDatasetSnapshot;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Data Service 内部读取解析接口。
 * Snapshot-only API 保持兼容；新 API 返回 Snapshot 与精确 Read Contract 的一致性绑定。
 */
@RestController
@RequestMapping("/internal/datasets")
public class PublishedDatasetReadResolutionController {

    private final PublishedDatasetReadResolutionService service;

    public PublishedDatasetReadResolutionController(PublishedDatasetReadResolutionService service) {
        this.service = service;
    }

    @GetMapping("/{datasetId}/read-resolution")
    public PublishedDatasetSnapshot resolve(
            @PathVariable String datasetId,
            @RequestParam(name = "datasetVersionId", required = false) String datasetVersionId
    ) {
        return datasetVersionId == null || datasetVersionId.isBlank()
                ? service.resolve(datasetId)
                : service.resolveVersion(datasetId, datasetVersionId);
    }

    @GetMapping("/{datasetId}/resolved-read-context")
    public ResolvedDatasetReadContext resolveContext(
            @PathVariable String datasetId,
            @RequestParam(name = "datasetVersionId", required = false) String datasetVersionId
    ) {
        return datasetVersionId == null || datasetVersionId.isBlank()
                ? service.resolveContext(datasetId)
                : service.resolveContext(datasetId, datasetVersionId);
    }

    @ExceptionHandler(PublishedDatasetReadResolutionService.DatasetNotPublishedException.class)
    public ResponseEntity<ApiError> handleNotPublished(
            PublishedDatasetReadResolutionService.DatasetNotPublishedException exception
    ) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND)
                .body(new ApiError("DATASET_NOT_PUBLISHED", exception.getMessage()));
    }

    @ExceptionHandler(PublishedDatasetReadResolutionService.DatasetVersionNotQueryableException.class)
    public ResponseEntity<ApiError> handleVersionNotQueryable(
            PublishedDatasetReadResolutionService.DatasetVersionNotQueryableException exception
    ) {
        String code = switch (exception.reason()) {
            case NOT_FOUND -> "DATASET_VERSION_NOT_FOUND";
            case NOT_PUBLISHED -> "DATASET_VERSION_NOT_PUBLISHED";
            case MANIFEST_UNAVAILABLE -> "DATASET_VERSION_MANIFEST_UNAVAILABLE";
        };
        return ResponseEntity.status(HttpStatus.NOT_FOUND)
                .body(new ApiError(code, exception.getMessage()));
    }

    @ExceptionHandler(PlatformManagementDatasetReadContractClient.DatasetReadContractNotFoundException.class)
    public ResponseEntity<ApiError> handleContractNotFound(
            PlatformManagementDatasetReadContractClient.DatasetReadContractNotFoundException exception
    ) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND)
                .body(new ApiError("DATASET_READ_CONTRACT_NOT_FOUND", exception.getMessage()));
    }

    public record ApiError(String code, String message) { }
}
