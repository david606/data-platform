package com.mtx.dataplatform.dataservice.publication;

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
 * Data Service 内部读取解析接口
 * 用途：输出当前已发布 Dataset Version 的固定读取快照，供后续 Doris Reader 适配器消费。
 * 该阶段不返回业务行数据，不接受客户端指定的物理表名或 SQL。
 * </pre>
 */
@RestController
@RequestMapping("/internal/datasets")
public class PublishedDatasetReadResolutionController {

    private final PublishedDatasetReadResolutionService service;

    public PublishedDatasetReadResolutionController(PublishedDatasetReadResolutionService service) {
        this.service = service;
    }

    @GetMapping("/{datasetId}/read-resolution")
    public PublishedDatasetSnapshot resolve(@PathVariable String datasetId) {
        return service.resolve(datasetId);
    }

    @ExceptionHandler(PublishedDatasetReadResolutionService.DatasetNotPublishedException.class)
    public ResponseEntity<ApiError> handleNotPublished(
            PublishedDatasetReadResolutionService.DatasetNotPublishedException exception
    ) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND)
                .body(new ApiError("DATASET_NOT_PUBLISHED", exception.getMessage()));
    }

    public record ApiError(String code, String message) { }
}
