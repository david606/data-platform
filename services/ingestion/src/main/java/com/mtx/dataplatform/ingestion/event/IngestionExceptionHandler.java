package com.mtx.dataplatform.ingestion.event;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice
public class IngestionExceptionHandler {
    @ExceptionHandler(IngestionConflictException.class)
    public ResponseEntity<ApiError> conflict(IngestionConflictException exception) {
        return ResponseEntity.status(HttpStatus.CONFLICT).body(new ApiError(exception.getMessage()));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<ApiError> badRequest(IllegalArgumentException exception) {
        String code = exception.getMessage() == null ? "INGESTION_REQUEST_INVALID" : exception.getMessage();
        return ResponseEntity.badRequest().body(new ApiError(code));
    }

    public record ApiError(String code) {}
}
