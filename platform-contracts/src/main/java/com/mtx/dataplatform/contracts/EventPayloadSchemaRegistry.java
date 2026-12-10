package com.mtx.dataplatform.contracts;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.networknt.schema.JsonSchema;
import com.networknt.schema.JsonSchemaFactory;
import com.networknt.schema.SpecVersion;
import com.networknt.schema.ValidationMessage;

import java.io.IOException;
import java.io.InputStream;
import java.time.Instant;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.regex.Pattern;

/**
 * Resolves immutable event payload schemas by the exact eventType/schemaVersion pair.
 * The registry is framework-neutral so producers and consumers can share the same contract gate.
 */
public final class EventPayloadSchemaRegistry {
    private static final Pattern EVENT_TYPE = Pattern.compile(
            "[a-z][a-z0-9]*\\.[a-z][a-z0-9]*\\.[a-z][a-z0-9]*");
    private static final Pattern CORRELATION_ID = Pattern.compile("[A-Za-z0-9._:-]{1,128}");

    private final ObjectMapper objectMapper;
    private final JsonSchemaFactory schemaFactory;
    private final ConcurrentMap<SchemaKey, JsonSchema> schemas = new ConcurrentHashMap<>();

    public EventPayloadSchemaRegistry() {
        this(new ObjectMapper());
    }

    public EventPayloadSchemaRegistry(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
        this.schemaFactory = JsonSchemaFactory.getInstance(SpecVersion.VersionFlag.V202012);
    }

    /** Validates envelope structure and the payload schema selected by exact event type and version. */
    public ValidatedEvent validate(String envelopeJson) {
        final JsonNode envelope;
        try {
            envelope = objectMapper.readTree(envelopeJson);
        } catch (JsonProcessingException exception) {
            throw new ContractValidationException("EVENT_ENVELOPE_INVALID");
        }

        if (envelope == null || !envelope.isObject()) {
            throw new ContractValidationException("EVENT_ENVELOPE_INVALID");
        }

        String eventId = requiredText(envelope, "eventId");
        String eventType = requiredText(envelope, "eventType");
        String correlationId = requiredText(envelope, "correlationId");
        String subject = requiredText(envelope, "subject");
        requiredText(envelope, "producer");
        requireInstant(envelope, "occurredAt");
        requireInstant(envelope, "createdAt");

        if (!EVENT_TYPE.matcher(eventType).matches()
                || !CORRELATION_ID.matcher(correlationId).matches()
                || !envelope.path("schemaVersion").isIntegralNumber()
                || !envelope.path("schemaVersion").canConvertToInt()
                || envelope.path("schemaVersion").asInt() < 1
                || !envelope.path("payload").isObject()) {
            throw new ContractValidationException("EVENT_ENVELOPE_INVALID");
        }

        JsonNode causationId = envelope.get("causationId");
        if (causationId != null && !causationId.isNull() && !causationId.isTextual()) {
            throw new ContractValidationException("EVENT_ENVELOPE_INVALID");
        }

        int schemaVersion = envelope.path("schemaVersion").asInt();
        JsonSchema schema = schemaFor(eventType, schemaVersion);
        Set<ValidationMessage> errors = schema.validate(envelope.path("payload"));
        if (!errors.isEmpty()) {
            // Persist a stable code only; payload values must not leak into operational diagnostics.
            throw new ContractValidationException("EVENT_PAYLOAD_SCHEMA_INVALID");
        }
        return new ValidatedEvent(eventId, eventType, schemaVersion, correlationId, subject, envelope.path("payload"));
    }

    private JsonSchema schemaFor(String eventType, int schemaVersion) {
        return schemas.computeIfAbsent(new SchemaKey(eventType, schemaVersion), this::loadSchema);
    }

    private JsonSchema loadSchema(SchemaKey key) {
        String resourceName = "schemas/events/" + key.eventType() + "/v" + key.schemaVersion() + ".schema.json";
        try (InputStream input = EventPayloadSchemaRegistry.class.getClassLoader()
                .getResourceAsStream(resourceName)) {
            if (input == null) throw new ContractValidationException("EVENT_SCHEMA_NOT_FOUND");
            return schemaFactory.getSchema(input);
        } catch (ContractValidationException exception) {
            throw exception;
        } catch (IOException exception) {
            throw new SchemaRegistryUnavailableException("EVENT_SCHEMA_RESOURCE_UNAVAILABLE", exception);
        } catch (RuntimeException exception) {
            throw new ContractValidationException("EVENT_SCHEMA_DEFINITION_INVALID");
        }
    }

    private static String requiredText(JsonNode object, String field) {
        JsonNode value = object.get(field);
        if (value == null || !value.isTextual() || value.asText().isBlank()) {
            throw new ContractValidationException("EVENT_ENVELOPE_INVALID");
        }
        return value.asText();
    }

    private static void requireInstant(JsonNode object, String field) {
        try {
            Instant.parse(requiredText(object, field));
        } catch (RuntimeException exception) {
            throw new ContractValidationException("EVENT_ENVELOPE_INVALID");
        }
    }

    private record SchemaKey(String eventType, int schemaVersion) {}

    public record ValidatedEvent(String eventId, String eventType, int schemaVersion,
                                 String correlationId, String subject, JsonNode payload) {}

    public static class ContractValidationException extends RuntimeException {
        private final String errorCode;

        public ContractValidationException(String errorCode) {
            super(errorCode);
            this.errorCode = errorCode;
        }

        public String errorCode() {
            return errorCode;
        }
    }

    public static class SchemaRegistryUnavailableException extends RuntimeException {
        public SchemaRegistryUnavailableException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
