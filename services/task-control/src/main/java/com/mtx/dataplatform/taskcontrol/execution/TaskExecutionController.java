package com.mtx.dataplatform.taskcontrol.execution;

import com.mtx.dataplatform.contracts.AcceptedExecutionResult;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * <pre>
 * Task Control 内部任务控制接口
 * 用途：提供任务创建、Attempt 分配和已接受执行结果查询能力。
 * 1. 执行结果只允许通过 Kafka 进入，不开放 REST 写入入口。
 * 2. 查询接口只返回 Task Control 已正式接受且身份完全匹配的结果。
 * 3. 本控制器属于内部服务接口，不应暴露到公网或公共 Gateway 路由。
 * </pre>
 */
@RestController
@RequestMapping("/internal/tasks")
public class TaskExecutionController {

    private final TaskExecutionService taskExecutionService;
    private final TaskAcceptedExecutionResultQueryService acceptedResultQueryService;

    /**
     * <pre>
     * 构造 Task Control 内部控制器
     * 用途：注入任务状态服务和只读 Accepted Result 查询服务，保持 HTTP 适配层不持有业务状态规则。
     * </pre>
     */
    public TaskExecutionController(
            TaskExecutionService taskExecutionService,
            TaskAcceptedExecutionResultQueryService acceptedResultQueryService
    ) {
        this.taskExecutionService = taskExecutionService;
        this.acceptedResultQueryService = acceptedResultQueryService;
    }

    /**
     * <pre>
     * 创建任务及首个 Attempt
     * 用途：委托 Task Control 服务在同一事务中创建任务和首个执行尝试。
     * 1. 初始 Fencing Token 从 1 开始。
     * 2. 创建执行控制记录不代表 Worker 已开始实际执行。
     * </pre>
     */
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public TaskExecutionService.TaskAssignment create(@RequestBody CreateTaskRequest request) {
        return taskExecutionService.createTask(request.taskType());
    }

    /**
     * <pre>
     * 分配新的 Attempt
     * 用途：为指定 Task 分配下一次执行尝试，并返回新的执行身份。
     * 1. 只有 RUNNING 状态的 Task 才允许分配。
     * 2. 新 Attempt 取得递增后的 Fencing Token，旧 Attempt 的迟到结果不能推进 Task 状态。
     * </pre>
     */
    @PostMapping("/{taskId}/attempts")
    public TaskExecutionService.TaskAssignment allocateNext(@PathVariable String taskId) {
        return taskExecutionService.allocateNextAttempt(taskId);
    }

    /**
     * <pre>
     * 查询已接受的执行结果凭证
     * 用途：按 Task、Attempt、Fencing Token 和 Event ID 四项身份查询 Task Control 的权威结果。
     * 1. 任一身份不匹配或没有已接受记录时返回 404。
     * 2. FAILED 仍是有效执行事实，但不代表满足数据发布条件。
     * </pre>
     */
    @GetMapping("/{taskId}/attempts/{attemptId}/accepted-result")
    public ResponseEntity<AcceptedExecutionResult> findAcceptedResult(
            @PathVariable String taskId,
            @PathVariable String attemptId,
            @RequestParam long fencingToken,
            @RequestParam String eventId
    ) {
        return acceptedResultQueryService.findAccepted(taskId, attemptId, fencingToken, eventId)
                .map(ResponseEntity::ok)
                .orElseGet(() -> ResponseEntity.notFound().build());
    }

    /**
     * <pre>
     * Task 创建请求
     * 用途：承载创建 Task 所需的任务类型。
     * </pre>
     */
    public record CreateTaskRequest(String taskType) {
    }
}
