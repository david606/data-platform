package com.mtx.dataplatform.contracts;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.networknt.schema.JsonSchema;
import com.networknt.schema.JsonSchemaFactory;
import com.networknt.schema.SpecVersion;
import com.networknt.schema.ValidationMessage;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Keeps the published execution-request JSON Schema, examples, and Java payload in sync.
 * Validation is deliberately performed against the exact event version, not a "latest" schema.
 */
class TaskExecutionRequestedSchemaTest {
    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();
    private static JsonSchema schema;

    @BeforeAll
    static void loadSchema() throws Exception {
        JsonSchemaFactory factory = JsonSchemaFactory.getInstance(SpecVersion.VersionFlag.V202012);
        try (InputStream input = resource("schemas/events/task.execution.requested/v1.schema.json")) {
            schema = factory.getSchema(input);
        }
    }

    @Test
    void validExampleMustConformToDraft202012Schema() throws Exception {
        JsonNode example = readResource("schemas/events/task.execution.requested/v1.valid.example.json");
        assertThat(validate(example)).isEmpty();
    }

    @Test
    void invalidExampleMustBeRejected() throws Exception {
        JsonNode example = readResource("schemas/events/task.execution.requested/v1.invalid.example.json");
        assertThat(validate(example)).isNotEmpty();
    }

    @Test
    void javaPayloadSerializationMustConformToPublishedSchema() throws Exception {
        var payload = new TaskExecutionRequestedPayload(
                "task-java-001", "attempt-java-001", 1L, "PIPELINE_EXECUTION",
                "orders-hourly", "v1",
                List.of(new TaskExecutionRequestedPayload.ImmutableReference(
                        "ingestion-record/record-java-001",
                        "sha256:aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa")),
                List.of());
        JsonNode serialized = OBJECT_MAPPER.readTree(OBJECT_MAPPER.writeValueAsBytes(payload));
        assertThat(validate(serialized)).isEmpty();
    }

    @Test
    void schemaMustRejectLatestMissingFieldsWrongTypesUnknownFieldsAndEmptyInputs() throws Exception {
        JsonNode valid = readResource("schemas/events/task.execution.requested/v1.valid.example.json");

        var latest = valid.deepCopy();
        ((com.fasterxml.jackson.databind.node.ObjectNode) latest).put("pipelineVersion", "latest");
        assertRejected(latest);

        var missing = valid.deepCopy();
        ((com.fasterxml.jackson.databind.node.ObjectNode) missing).remove("attemptId");
        assertRejected(missing);

        var wrongType = valid.deepCopy();
        ((com.fasterxml.jackson.databind.node.ObjectNode) wrongType).put("fencingToken", "1");
        assertRejected(wrongType);

        var unknown = valid.deepCopy();
        ((com.fasterxml.jackson.databind.node.ObjectNode) unknown).put("unexpectedField", true);
        assertRejected(unknown);

        var emptyInputs = valid.deepCopy();
        ((com.fasterxml.jackson.databind.node.ObjectNode) emptyInputs).putArray("inputRefs");
        assertRejected(emptyInputs);
    }

    @Test
    void schemaMustRejectLatestReferenceVersionAndMalformedReference() throws Exception {
        JsonNode valid = readResource("schemas/events/task.execution.requested/v1.valid.example.json");

        var latestReference = valid.deepCopy();
        ((com.fasterxml.jackson.databind.node.ObjectNode) latestReference)
                .withArray("inputRefs").get(0).deepCopy();
        ((com.fasterxml.jackson.databind.node.ObjectNode) latestReference.path("inputRefs").get(0))
                .put("version", "latest");
        assertRejected(latestReference);

        var missingReferenceVersion = valid.deepCopy();
        ((com.fasterxml.jackson.databind.node.ObjectNode) missingReferenceVersion.path("inputRefs").get(0))
                .remove("version");
        assertRejected(missingReferenceVersion);
    }

    private static void assertRejected(JsonNode node) {
        Set<ValidationMessage> errors = validate(node);
        assertThat(errors).isNotEmpty();
    }

    private static Set<ValidationMessage> validate(JsonNode node) {
        return schema.validate(node);
    }

    private static JsonNode readResource(String name) throws Exception {
        try (InputStream input = resource(name)) {
            return OBJECT_MAPPER.readTree(input);
        }
    }

    private static InputStream resource(String name) {
        InputStream input = TaskExecutionRequestedSchemaTest.class.getClassLoader().getResourceAsStream(name);
        if (input == null) throw new IllegalStateException("Missing contract resource: " + name);
        return input;
    }
}
