package com.mtx.dataplatform.dataservice.queryexecution;

import com.mtx.dataplatform.dataservice.publication.PublishedDatasetReadResolutionService;
import com.mtx.dataplatform.dataservice.queryexecution.reader.PhysicalReaderRegistry;
import com.mtx.dataplatform.dataservice.queryregistry.QueryDefinitionResolver;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Objects;

/**
 * Internal governed-query endpoint. The request selects an exact Query Definition and supplies
 * parameter/template values only; SQL, field IDs and physical storage identifiers are never accepted.
 *
 * <p>This endpoint is intended for the platform's trusted internal network in the current POC.
 * Production exposure must be protected by the platform's service authentication and authorization
 * policy before it is made reachable outside that boundary.</p>
 */
@RestController
@RequestMapping("/internal/datasets/{datasetId}/queries")
public final class QueryExecutionController {

    private final QueryExecutionService queryExecutionService;

    public QueryExecutionController(QueryExecutionService queryExecutionService) {
        this.queryExecutionService = Objects.requireNonNull(queryExecutionService, "queryExecutionService");
    }

    @PostMapping("/{queryId}/versions/{queryVersion}/execute")
    public QueryExecutionService.QueryExecutionResult execute(
            @PathVariable String datasetId,
            @PathVariable String queryId,
            @PathVariable String queryVersion,
            @RequestBody QueryRequestValidator.QueryRequest request
    ) {
        return queryExecutionService.execute(datasetId, queryId, queryVersion, request);
    }

    /**
     * 将查询执行预算耗尽映射为网关超时；响应只表达请求未能按时完成，不代表底层查询已确认取消。
     */
    @ExceptionHandler(QueryExecutionService.QueryExecutionTimeoutException.class)
    public ResponseEntity<ApiError> handleExecutionTimeout(
            QueryExecutionService.QueryExecutionTimeoutException exception
    ) {
        return ResponseEntity.status(HttpStatus.GATEWAY_TIMEOUT)
                .body(new ApiError("QUERY_EXECUTION_TIMEOUT", "Query execution exceeded its time budget"));
    }

    @ExceptionHandler(QueryRequestValidator.QueryRequestValidationException.class)
    public ResponseEntity<ApiError> handleInvalidRequest(
            QueryRequestValidator.QueryRequestValidationException exception
    ) {
        return ResponseEntity.badRequest().body(new ApiError(exception.code(), exception.getMessage()));
    }

    @ExceptionHandler({
            PublishedDatasetReadResolutionService.DatasetNotPublishedException.class,
            PublishedDatasetReadResolutionService.DatasetVersionNotQueryableException.class,
            QueryDefinitionResolver.QueryDefinitionNotFoundException.class
    })
    public ResponseEntity<ApiError> handleNotFound(RuntimeException exception) {
        String code;
        if (exception instanceof PublishedDatasetReadResolutionService.DatasetVersionNotQueryableException version) {
            code = switch (version.reason()) {
                case NOT_FOUND -> "DATASET_VERSION_NOT_FOUND";
                case NOT_PUBLISHED -> "DATASET_VERSION_NOT_PUBLISHED";
                case MANIFEST_UNAVAILABLE -> "DATASET_VERSION_MANIFEST_UNAVAILABLE";
            };
        } else if (exception instanceof PublishedDatasetReadResolutionService.DatasetNotPublishedException) {
            code = "DATASET_NOT_PUBLISHED";
        } else {
            code = "QUERY_DEFINITION_NOT_FOUND";
        }
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(new ApiError(code, exception.getMessage()));
    }

    @ExceptionHandler({
            PublishedDatasetReadResolutionService.ContractBindingException.class,
            QueryDefinitionResolver.QueryDefinitionNotExecutableException.class,
            QueryExecutionService.QueryDefinitionBindingException.class
    })
    public ResponseEntity<ApiError> handleConflict(RuntimeException exception) {
        String code = exception instanceof PublishedDatasetReadResolutionService.ContractBindingException
                || exception instanceof QueryExecutionService.QueryDefinitionBindingException
                ? "PUBLISHED_CONTRACT_BINDING_CONFLICT" : "QUERY_DEFINITION_NOT_EXECUTABLE";
        return ResponseEntity.status(HttpStatus.CONFLICT).body(new ApiError(code, exception.getMessage()));
    }

    @ExceptionHandler({
            QueryExecutionService.PhysicalReaderUnavailableException.class,
            PhysicalReaderRegistry.UnsupportedStorageRouteException.class
    })
    public ResponseEntity<ApiError> handleReaderUnavailable(RuntimeException exception) {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .body(new ApiError("PHYSICAL_READER_UNAVAILABLE", exception.getMessage()));
    }

    @ExceptionHandler(QueryExecutionService.ReaderContractViolationException.class)
    public ResponseEntity<ApiError> handleReaderContractViolation(
            QueryExecutionService.ReaderContractViolationException exception
    ) {
        return ResponseEntity.status(HttpStatus.BAD_GATEWAY)
                .body(new ApiError("PHYSICAL_READER_CONTRACT_VIOLATION", exception.getMessage()));
    }

    public record ApiError(String code, String message) { }
}
