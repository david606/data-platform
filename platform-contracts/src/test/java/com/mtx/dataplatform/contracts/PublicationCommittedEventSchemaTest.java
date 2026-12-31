package com.mtx.dataplatform.contracts;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PublicationCommittedEventSchemaTest {

    private final ObjectMapper mapper = new ObjectMapper();
    private final EventPayloadSchemaRegistry registry = new EventPayloadSchemaRegistry(mapper);

    @Test
    void validatesMeituanOdsCommittedPayload() throws Exception {
        String publicationId = "mt-dwd-publication-001";
        String event = mapper.writeValueAsString(Map.of(
                "eventId", UUID.randomUUID().toString(),
                "eventType", "dataset.publication.committed",
                "schemaVersion", 1,
                "occurredAt", Instant.parse("2026-12-31T00:00:00Z").toString(),
                "createdAt", Instant.parse("2026-12-31T00:00:01Z").toString(),
                "producer", "platform-management",
                "subject", "publication/" + publicationId,
                "correlationId", publicationId,
                "payload", Map.of(
                        "publicationId", publicationId,
                        "datasetId", "dataset.example.meituan-order",
                        "datasetVersionId", "version-meituan-ods-001",
                        "odsRowRef", "ods-row://ods_meituan_order/task-ods-1/attempt-ods-1/1/1")));
        var validated = registry.validate(event);
        assertThat(validated.eventType()).isEqualTo("dataset.publication.committed");
        assertThat(validated.payload().path("datasetId").asText())
                .isEqualTo("dataset.example.meituan-order");
    }

    @Test
    void rejectsNonMeituanOdsRowRef() throws Exception {
        String event = mapper.writeValueAsString(Map.of(
                "eventId", UUID.randomUUID().toString(),
                "eventType", "dataset.publication.committed",
                "schemaVersion", 1,
                "occurredAt", "2026-12-31T00:00:00Z",
                "createdAt", "2026-12-31T00:00:01Z",
                "producer", "platform-management",
                "subject", "publication/p1",
                "correlationId", "p1",
                "payload", Map.of(
                        "publicationId", "p1",
                        "datasetId", "dataset.example.meituan-order",
                        "datasetVersionId", "v1",
                        "odsRowRef", "ods-row://ods_taobao_shangou_order/t/a/1/1")));
        assertThatThrownBy(() -> registry.validate(event))
                .isInstanceOf(EventPayloadSchemaRegistry.ContractValidationException.class)
                .hasMessage("EVENT_PAYLOAD_SCHEMA_INVALID");
    }
}
