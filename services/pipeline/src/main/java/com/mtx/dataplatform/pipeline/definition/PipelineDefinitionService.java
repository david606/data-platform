package com.mtx.dataplatform.pipeline.definition;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;

/** 校验业务输入并协调 Pipeline Definition / immutable Version 用例。 */
@Service
public class PipelineDefinitionService {
    private static final Pattern VERSION = Pattern.compile("v[1-9][0-9]{0,18}");
    private final PipelineDefinitionRepository repository;
    private final ObjectMapper objectMapper;

    public PipelineDefinitionService(PipelineDefinitionRepository repository, ObjectMapper objectMapper) {
        this.repository = repository;
        this.objectMapper = objectMapper;
    }

    public PipelineDefinitionRepository.Definition create(String name, String description) {
        validateName(name);
        validateDescription(description);
        return repository.createDefinition(name.trim(), normalizeDescription(description));
    }

    public PipelineDefinitionRepository.Definition update(String id, String name, String description) {
        requireUuid(id);
        validateName(name);
        validateDescription(description);
        return repository.updateDefinition(id, name.trim(), normalizeDescription(description));
    }

    public PipelineDefinitionRepository.Definition getDefinition(String id) {
        requireUuid(id);
        return repository.findDefinition(id).orElseThrow(() ->
                new PipelineDefinitionRepository.DefinitionNotFoundException(id));
    }

    public PipelineDefinitionRepository.Version createVersion(String id, String snapshot) {
        requireUuid(id);
        if (snapshot == null || snapshot.isBlank()) throw new IllegalArgumentException("snapshot is required");
        try {
            objectMapper.readTree(snapshot);
        } catch (JsonProcessingException exception) {
            throw new IllegalArgumentException("snapshot must contain valid JSON", exception);
        }
        // 以调用方提供的原始字符串计算摘要并持久化，不通过 ObjectMapper 重序列化。
        return repository.createVersion(id, snapshot);
    }

    public List<PipelineDefinitionRepository.Version> listVersions(String id) {
        requireUuid(id);
        if (repository.findDefinition(id).isEmpty())
            throw new PipelineDefinitionRepository.DefinitionNotFoundException(id);
        return repository.findVersions(id);
    }

    public PipelineDefinitionRepository.Version getVersion(String id, String version) {
        validateVersionIdentity(id, version);
        return repository.findVersion(id, version).orElseThrow(() ->
                new PipelineDefinitionRepository.VersionNotFoundException(id, version));
    }

    public PipelineDefinitionRepository.Version publish(String id, String version) {
        validateVersionIdentity(id, version);
        return repository.transition(id, version, "DRAFT", "PUBLISHED");
    }

    public PipelineDefinitionRepository.Version retire(String id, String version) {
        validateVersionIdentity(id, version);
        return repository.transition(id, version, "PUBLISHED", "RETIRED");
    }

    private static void validateVersionIdentity(String id, String version) {
        requireUuid(id);
        if (version == null || !VERSION.matcher(version).matches())
            throw new IllegalArgumentException("pipelineVersion must be an explicit immutable version such as v1");
    }

    private static void requireUuid(String id) {
        try {
            if (id == null || !UUID.fromString(id).toString().equals(id.toLowerCase()))
                throw new IllegalArgumentException("pipelineId must be a UUID");
        } catch (RuntimeException exception) {
            throw new IllegalArgumentException("pipelineId must be a UUID", exception);
        }
    }

    private static void validateName(String name) {
        if (name == null || name.isBlank() || name.trim().length() > 128)
            throw new IllegalArgumentException("name must contain 1 to 128 characters");
    }

    private static void validateDescription(String description) {
        if (description != null && description.length() > 1024)
            throw new IllegalArgumentException("description must not exceed 1024 characters");
    }

    private static String normalizeDescription(String description) {
        return description == null || description.isBlank() ? null : description;
    }
}