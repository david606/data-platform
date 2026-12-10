package com.mtx.dataplatform.contracts;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Verifies exact schema selection and deterministic rejection behavior. */
class EventPayloadSchemaRegistryTest {
    private final EventPayloadSchemaRegistry registry = new EventPayloadSchemaRegistry(new ObjectMapper());

    @Test
    void shouldValidatePayloadUsingExactEventTypeAndSchemaVersion() {
        var result = registry.validate(validEnvelope());
        assertThat(result.eventId()).isEqualTo("4d2a0c5e-2f9a-4c8f-8b7d-9f5b4d2c1a00");
        assertThat(result.eventType()).isEqualTo("task.execution.requested");
        assertThat(result.schemaVersion()).isEqualTo(1);
        assertThat(result.correlationId()).isEqualTo("correlation-001");
        assertThat(result.payload().path("taskId").asText()).isEqualTo("task-001");
    }

    @Test
    void shouldRejectUnknownSchemaVersionAsDeterministicContractFailure() {
        String envelope = validEnvelope().replace("\"schemaVersion\":1", "\"schemaVersion\":2");
        assertThatThrownBy(() -> registry.validate(envelope))
                .isInstanceOf(EventPayloadSchemaRegistry.ContractValidationException.class)
                .hasMessage("EVENT_SCHEMA_NOT_FOUND");
    }

    @Test
    void shouldRejectFractionalSchemaVersionInsteadOfTruncatingIt() {
        String envelope = validEnvelope().replace("\\"schemaVersion\\":1", "\\"schemaVersion\\":1.5");
        assertThatThrownBy(() -> registry.validate(envelope))
                .isInstanceOf(EventPayloadSchemaRegistry.ContractValidationException.class)
                .hasMessage("EVENT_ENVELOPE_INVALID");
    }

    @Test
    void shouldRejectPayloadThatDoesNotConformToSelectedSchema() {
        String envelope = validEnvelope().replace("\"taskType\":\"PIPELINE_EXECUTION\"",
                "\"taskType\":\"PIPELINE_EXECUTION\",\"unexpected\":true");
        assertThatThrownBy(() -> registry.validate(envelope))
                .isInstanceOf(EventPayloadSchemaRegistry.ContractValidationException.class)
                .hasMessage("EVENT_PAYLOAD_SCHEMA_INVALID");
    }

    private static String validEnvelope() {
        return """
                {
                  "eventId":"4d2a0c5e-2f9a-4c8f-8b7d-9f5b4d2c1a00",
                  "eventType":"task.execution.requested",
                  "schemaVersion":1,
                  "occurredAt":"2026-12-10T00:00:00Z",
                  "createdAt":"2026-12-10T00:00:00Z",
                  "producer":"task-control",
                  "subject":"task/task-001",
                  "correlationId":"correlation-001",
                  "causationId":null,
                  "payload":{
                    "taskId":"task-001",
                    "attemptId":"attempt-001",
                    "fencingToken":1,
                    "taskType":"PIPELINE_EXECUTION",
                    "pipelineId":"pipeline-001",
                    "pipelineVersion":"v1",
                    "inputRefs":[{"ref":"input/001","version":"v1"}],
                    "resourceRefs":[]
                  }
                }
                """;
    }
}
