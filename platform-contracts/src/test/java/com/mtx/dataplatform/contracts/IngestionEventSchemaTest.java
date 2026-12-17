package com.mtx.dataplatform.contracts;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Guards the accepted-record v1 schema and its fail-closed version selection. */
class IngestionEventSchemaTest {
    private final ObjectMapper mapper = new ObjectMapper();
    private final EventPayloadSchemaRegistry registry = new EventPayloadSchemaRegistry(mapper);

    @Test
    void acceptedRecordPayloadValidatesAgainstItsPinnedSchema() throws Exception {
        String id = UUID.randomUUID().toString();
        String event = mapper.writeValueAsString(Map.of(
                "eventId", UUID.randomUUID().toString(),
                "eventType", "ingestion.record.accepted",
                "schemaVersion", 1,
                "occurredAt", Instant.parse("2026-12-17T00:00:00Z").toString(),
                "createdAt", Instant.parse("2026-12-17T00:00:01Z").toString(),
                "producer", "ingestion",
                "subject", "ingestion-record/" + id,
                "correlationId", "corr-1",
                "payload", Map.of(
                        "ingestionRecordId", id,
                        "sourceId", "pos-a",
                        "sourceInstanceId", "pos-a-store-001",
                        "sourceEventId", "event-1",
                        "payloadSha256", "a".repeat(64),
                        "rawPayloadRef", "ingestion-record/" + id + "/raw-payload")));
        var validated = registry.validate(event);
        assertThat(validated.eventType()).isEqualTo("ingestion.record.accepted");
        assertThat(validated.payload().path("ingestionRecordId").asText()).isEqualTo(id);
    }

    @Test
    void acceptedRecordRejectsMissingSourceInstanceAndNonOpaqueRawReference() throws Exception {
        String id = UUID.randomUUID().toString();
        String event = mapper.writeValueAsString(Map.of(
                "eventId", UUID.randomUUID().toString(),
                "eventType", "ingestion.record.accepted",
                "schemaVersion", 1,
                "occurredAt", "2026-12-17T00:00:00Z",
                "createdAt", "2026-12-17T00:00:01Z",
                "producer", "ingestion",
                "subject", "ingestion-record/" + id,
                "correlationId", "corr-1",
                "payload", Map.of(
                        "ingestionRecordId", id,
                        "sourceId", "pos-a",
                        "sourceEventId", "event-1",
                        "payloadSha256", "a".repeat(64),
                        "rawPayloadRef", "https://example.invalid/raw-payload")));
        assertThatThrownBy(() -> registry.validate(event))
                .isInstanceOf(EventPayloadSchemaRegistry.ContractValidationException.class)
                .hasMessage("EVENT_PAYLOAD_SCHEMA_INVALID");
    }

    @Test
    void unsupportedAcceptedRecordSchemaVersionFailsClosed() throws Exception {
        String id = UUID.randomUUID().toString();
        String event = mapper.writeValueAsString(Map.of(
                "eventId", UUID.randomUUID().toString(),
                "eventType", "ingestion.record.accepted",
                "schemaVersion", 2,
                "occurredAt", "2026-12-17T00:00:00Z",
                "createdAt", "2026-12-17T00:00:01Z",
                "producer", "ingestion",
                "subject", "ingestion-record/" + id,
                "correlationId", "corr-1",
                "payload", Map.of("ingestionRecordId", id)));
        assertThatThrownBy(() -> registry.validate(event))
                .isInstanceOf(EventPayloadSchemaRegistry.ContractValidationException.class)
                .hasMessage("EVENT_SCHEMA_NOT_FOUND");
    }
}
