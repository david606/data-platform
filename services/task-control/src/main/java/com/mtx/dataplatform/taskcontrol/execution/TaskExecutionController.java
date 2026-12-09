package com.mtx.dataplatform.taskcontrol.execution;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.bind.annotation.ResponseStatus;

/**
 * Internal control commands for creating a task and granting a new attempt.
 * Execution results are not accepted over REST; the Kafka adapter owns that boundary.
 */
@RestController
@RequestMapping("/internal/tasks")
public class TaskExecutionController {

    private final TaskExecutionService taskExecutionService;

    public TaskExecutionController(TaskExecutionService taskExecutionService) {
        this.taskExecutionService = taskExecutionService;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public TaskExecutionService.TaskAssignment create(@RequestBody CreateTaskRequest request) {
        return taskExecutionService.createTask(request.taskType());
    }

    @PostMapping("/{taskId}/attempts")
    public TaskExecutionService.TaskAssignment allocateNext(@PathVariable String taskId) {
        return taskExecutionService.allocateNextAttempt(taskId);
    }

    public record CreateTaskRequest(String taskType) {
    }
}
