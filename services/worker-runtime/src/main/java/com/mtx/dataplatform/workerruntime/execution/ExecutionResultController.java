package com.mtx.dataplatform.workerruntime.execution;

import org.springframework.http.HttpStatus;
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

    public ExecutionResultController(ExecutionResultService service) { this.service = service; }

    @PostMapping("/{taskId}/attempts/{attemptId}/result")
    @ResponseStatus(HttpStatus.ACCEPTED)
    /**
     * <pre>
     * 提交模拟执行结果。
 * 用途：将内部 HTTP 请求交给执行结果服务，在本地事务中保存结果事实和 Outbox 事件；202 不代表 Kafka 或 Task Control 已确认。
     * 结果记录与 Outbox 事件在 Worker Runtime 本地事务中持久化，Kafka 发送由后台发布器负责。
     * </pre>
     */
    public ExecutionResultService.Submission submit(
            @PathVariable String taskId,
            @PathVariable String attemptId,
            @RequestBody ExecutionResultRequest request) {
        return service.submit(taskId, attemptId, request);
    }
}
