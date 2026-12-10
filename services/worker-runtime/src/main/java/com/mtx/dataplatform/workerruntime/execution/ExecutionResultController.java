package com.mtx.dataplatform.workerruntime.execution;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * Worker Runtime legacy simulation result endpoint.
 * It does not carry Worker Claim credentials and therefore must remain opt-in.
 */
@RestController
@RequestMapping("/internal/executions")
@ConditionalOnProperty(prefix = "worker-runtime.execution-result.http",
        name = "enabled", havingValue = "true")
public class ExecutionResultController {
    private final ExecutionResultService service;

    public ExecutionResultController(ExecutionResultService service) {
        this.service = service;
    }

    @PostMapping("/{taskId}/attempts/{attemptId}/result")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public ExecutionResultService.Submission submit(
            @PathVariable String taskId,
            @PathVariable String attemptId,
            @RequestBody ExecutionResultRequest request) {
        return service.submit(taskId, attemptId, request);
    }

    @ExceptionHandler(LocalWorkerOutputWriter.OutputConflictException.class)
    public ResponseEntity<ApiError> handleOutputConflict(
            LocalWorkerOutputWriter.OutputConflictException exception) {
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(new ApiError("WORKER_OUTPUT_IMMUTABLE_CONFLICT", exception.getMessage()));
    }

    @ExceptionHandler(LocalWorkerOutputWriter.OutputStorageException.class)
    public ResponseEntity<ApiError> handleOutputStorageFailure(
            LocalWorkerOutputWriter.OutputStorageException exception) {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .body(new ApiError("WORKER_OUTPUT_STORAGE_UNAVAILABLE", exception.getMessage()));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<ApiError> handleInvalidRequest(IllegalArgumentException exception) {
        return ResponseEntity.badRequest().body(new ApiError("INVALID_EXECUTION_RESULT", exception.getMessage()));
    }

    public record ApiError(String code, String message) {}
}
