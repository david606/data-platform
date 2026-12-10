package com.mtx.dataplatform.workerruntime.execution;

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
 * <pre>
 * Worker Runtime 执行结果内部接口
 * 用途：接收当前模拟执行器产生的执行结果，并持久化结果与待发布事件。
 * 1. 此接口是本地联调入口，后续由真实 Worker Executor 调用服务层替代。
 * 2. HTTP 202 仅表示本地事务已接受提交，不表示 Kafka 已投递或 Task Control 已接受。
 * 3. 本接口不校验 Task 当前状态，不拥有 Attempt 或 Fencing Token 的权威性。
 * </pre>
 */
@RestController
@RequestMapping("/internal/executions")
public class ExecutionResultController {

    private final ExecutionResultService service;

    /**
     * <pre>
     * 构造执行结果控制器
     * 用途：注入 Worker 执行结果持久化服务，不在 HTTP 适配层实现 Outbox 或 Kafka 逻辑。
     * </pre>
     */
    public ExecutionResultController(ExecutionResultService service) {
        this.service = service;
    }

    /**
     * <pre>
     * 提交模拟执行结果
     * 用途：接收一次 Task Attempt 的执行结果，并由服务层在本地事务中保存结果事实和 Outbox 事件。
     * HTTP 202 只表示本地已接受提交，不表示 Kafka 已投递或 Task Control 已接受。
     * </pre>
     */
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
            LocalWorkerOutputWriter.OutputConflictException exception
    ) {
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(new ApiError("WORKER_OUTPUT_IMMUTABLE_CONFLICT", exception.getMessage()));
    }

    @ExceptionHandler(LocalWorkerOutputWriter.OutputStorageException.class)
    public ResponseEntity<ApiError> handleOutputStorageFailure(
            LocalWorkerOutputWriter.OutputStorageException exception
    ) {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .body(new ApiError("WORKER_OUTPUT_STORAGE_UNAVAILABLE", exception.getMessage()));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<ApiError> handleInvalidRequest(IllegalArgumentException exception) {
        return ResponseEntity.badRequest().body(new ApiError("INVALID_EXECUTION_RESULT", exception.getMessage()));
    }

    public record ApiError(String code, String message) {
    }
}
