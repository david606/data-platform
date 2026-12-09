package com.mtx.dataplatform.workerruntime.execution;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Local-only smoke endpoint used until the real worker executor is connected. */
@RestController
@RequestMapping("/internal/executions")
public class ExecutionResultController {
    private final ExecutionResultService service;

    public ExecutionResultController(ExecutionResultService service) { this.service = service; }

    @PostMapping("/{taskId}/attempts/{attemptId}/result")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public ExecutionResultService.Submission submit(
            @PathVariable String taskId,
            @PathVariable String attemptId,
            @RequestBody ExecutionResultRequest request) {
        return service.submit(taskId, attemptId, request);
    }
}
