package com.mtx.dataplatform.pipeline.definition;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/** 将稳定的管理错误映射为明确 HTTP 状态，不泄露 SQL 或内部异常细节。 */
@RestControllerAdvice
public class PipelineApiExceptionHandler {
    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<ApiError> badRequest(IllegalArgumentException exception) {
        return ResponseEntity.badRequest().body(new ApiError("INVALID_REQUEST", exception.getMessage()));
    }

    @ExceptionHandler({
            PipelineDefinitionRepository.DefinitionNotFoundException.class,
            PipelineDefinitionRepository.VersionNotFoundException.class
    })
    public ResponseEntity<ApiError> notFound(RuntimeException exception) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND)
                .body(new ApiError("PIPELINE_NOT_FOUND", exception.getMessage()));
    }

    @ExceptionHandler(PipelineDefinitionRepository.InvalidLifecycleTransitionException.class)
    public ResponseEntity<ApiError> conflict(RuntimeException exception) {
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(new ApiError("INVALID_LIFECYCLE_TRANSITION", exception.getMessage()));
    }

    public record ApiError(String code, String message) {}
}