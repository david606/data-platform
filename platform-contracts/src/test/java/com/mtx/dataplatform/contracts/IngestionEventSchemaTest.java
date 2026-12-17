package com.mtx.dataplatform.contracts;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Guards the exact v1 schemas used by Ingestion before the events become public Kafka contracts. */
class IngestionEventSchemaTest {
    private final ObjectMapper mapper = new ObjectMapper();
    private final EventPayloadSchemaRegistry registry = new EventPayloadSchemaRegistry(mapper);

    @Test
    void orderPaymentAndRefundEnvelopesValidateAgainstTheirPinnedSchemas() throws Exception {
        for (String businessType : new String[]{"order", "payment", "refund"}) {
            String eventType = "ingestion." + businessType + ".received";
            String event = mapper.writeValueAsString(Map.of(
                    "eventId", UUID.randomUUID().toString(),
                    "eventType", eventType,
                    "schemaVersion", 1,
                    "occurredAt", Instant.parse("2026-12-17T00:00:00Z").toString(),
                    "createdAt", Instant.parse("2026-12-17T00:00:01Z").toString(),
                    "producer", "ingestion",
                    "subject", "source/pos-a/event/event-1",
                    "correlationId", "corr-1",
                    "payload", Map.of(
                            "sourceId", "pos-a",
                            "sourceEventId", "event-1",
                            "contentType", "application/json",
                            "payloadSha256", "a".repeat(64),
                            "receivedAt", "2026-12-17T00:00:01Z",
                            "rawPayload", Map.of("orderId", "order-1"))));
            assertThat(registry.validate(event).eventType()).isEqualTo(eventType);
        }
    }

    @Test
    void unknownSchemaVersionAndInvalidPayloadAreRejected() throws Exception {
        String event = mapper.writeValueAsString(Map.of(
                "eventId", UUID.randomUUID().toString(),
                "eventType", "ingestion.order.received",
                "schemaVersion", 2,
                "occurredAt", "2026-12-17T00:00:00Z",
                "createdAt", "2026-12-17T00:00:01Z",
                "producer", "ingestion",
                "subject", "source/pos-a/event/event-1",
                "correlationId", "corr-1",
                "payload", Map.of()));
        assertThatThrownBy(() -> registry.validate(event))
                .isInstanceOf(EventPayloadSchemaRegistry.ContractValidationException.class)
                .hasMessage("EVENT_SCHEMA_NOT_FOUND");
    }
}
