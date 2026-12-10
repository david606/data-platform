package com.mtx.dataplatform.taskcontrol.execution;

import com.mtx.dataplatform.contracts.AcceptedExecutionResult;
import com.mtx.dataplatform.contracts.TaskExecutionRequestedPayload;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/** Internal Task Control API; task creation must provide immutable execution context. */
@RestController
@RequestMapping("/internal/tasks")
public class TaskExecutionController {
    private final TaskExecutionService taskExecutionService;
    private final TaskAcceptedExecutionResultQueryService acceptedResultQueryService;

    public TaskExecutionController(TaskExecutionService taskExecutionService,
                                   TaskAcceptedExecutionResultQueryService acceptedResultQueryService) {
        this.taskExecutionService = taskExecutionService;
        this.acceptedResultQueryService = acceptedResultQueryService;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public TaskExecutionService.TaskAssignment create(@RequestBody CreateTaskRequest request) {
        return taskExecutionService.createTask(new TaskExecutionService.TaskCreationCommand(
                request.taskType(), request.pipelineId(), request.pipelineVersion(),
                request.inputRefs(), request.resourceRefs() == null ? List.of() : request.resourceRefs(),
                request.correlationId()));
    }

    @PostMapping("/{taskId}/attempts")
    public TaskExecutionService.TaskAssignment allocateNext(@PathVariable String taskId) {
        return taskExecutionService.allocateNextAttempt(taskId);
    }

    @GetMapping("/{taskId}/attempts/{attemptId}/accepted-result")
    public ResponseEntity<AcceptedExecutionResult> findAcceptedResult(
            @PathVariable String taskId, @PathVariable String attemptId,
            @RequestParam long fencingToken, @RequestParam String eventId) {
        return acceptedResultQueryService.findAccepted(taskId, attemptId, fencingToken, eventId)
                .map(ResponseEntity::ok).orElseGet(() -> ResponseEntity.notFound().build());
    }

    public record CreateTaskRequest(String taskType, String pipelineId, String pipelineVersion,
            List<TaskExecutionRequestedPayload.ImmutableReference> inputRefs,
            List<TaskExecutionRequestedPayload.ImmutableReference> resourceRefs, String correlationId) {}
}
