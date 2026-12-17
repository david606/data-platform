package com.mtx.dataplatform.pipeline.definition;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/** Pipeline 内部管理 API；所有版本操作都要求精确 pipelineVersion。 */
@RestController
@RequestMapping("/internal/pipelines")
public class PipelineDefinitionController {
    private final PipelineDefinitionService service;

    public PipelineDefinitionController(PipelineDefinitionService service) { this.service = service; }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public PipelineDefinitionRepository.Definition create(@RequestBody CreateDefinitionRequest request) {
        return service.create(request.name(), request.description());
    }

    @GetMapping("/{pipelineId}")
    public PipelineDefinitionRepository.Definition get(@PathVariable String pipelineId) {
        return service.getDefinition(pipelineId);
    }

    @PutMapping("/{pipelineId}")
    public PipelineDefinitionRepository.Definition update(@PathVariable String pipelineId,
                                                           @RequestBody UpdateDefinitionRequest request) {
        return service.update(pipelineId, request.name(), request.description());
    }

    @PostMapping("/{pipelineId}/versions")
    @ResponseStatus(HttpStatus.CREATED)
    public PipelineDefinitionRepository.Version createVersion(@PathVariable String pipelineId,
                                                                @RequestBody CreateVersionRequest request) {
        return service.createVersion(pipelineId, request.snapshot());
    }

    @GetMapping("/{pipelineId}/versions")
    public List<PipelineDefinitionRepository.Version> listVersions(@PathVariable String pipelineId) {
        service.getDefinition(pipelineId);
        return service.listVersions(pipelineId);
    }

    @GetMapping("/{pipelineId}/versions/{pipelineVersion}")
    public PipelineDefinitionRepository.Version getVersion(@PathVariable String pipelineId,
                                                              @PathVariable String pipelineVersion) {
        return service.getVersion(pipelineId, pipelineVersion);
    }

    @PostMapping("/{pipelineId}/versions/{pipelineVersion}/publish")
    public PipelineDefinitionRepository.Version publish(@PathVariable String pipelineId,
                                                          @PathVariable String pipelineVersion) {
        return service.publish(pipelineId, pipelineVersion);
    }

    @PostMapping("/{pipelineId}/versions/{pipelineVersion}/retire")
    public PipelineDefinitionRepository.Version retire(@PathVariable String pipelineId,
                                                         @PathVariable String pipelineVersion) {
        return service.retire(pipelineId, pipelineVersion);
    }

    public record CreateDefinitionRequest(String name, String description) {}
    public record UpdateDefinitionRequest(String name, String description) {}
    public record CreateVersionRequest(String snapshot) {}
}