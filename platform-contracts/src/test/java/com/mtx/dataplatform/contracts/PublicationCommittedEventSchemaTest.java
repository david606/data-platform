package com.mtx.dataplatform.contracts;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * {@code dataset.publication.committed} 的版本共存约束。
 *
 * <p>v1 是 ODS→DWD 的 {@code odsRowRef} 形态，v2 是 DWS→ADS 的统计窗口形态。
 * 两个版本按消息声明的 {@code schemaVersion} 精确选择，<b>不得互相兼容解析</b>：
 * 用 v2 载荷声明 v1 必须失败，用 v1 载荷声明 v2 也必须失败。这条约束是
 * 「扩展事件契约不能破坏已验收链路」的可执行形式。</p>
 */
class PublicationCommittedEventSchemaTest {

    private static final String ODS_ROW_REF = "ods-row://ods_meituan_order/task-ods-1/attempt-ods-1/1/1";
    private static final String WINDOW_REF = "dws-window://2026-12-31";
    private static final String WINDOW_DIGEST =
            "73b9159d3e174731704d69e59a6f844e6bb9fa617725d954cf0580d981eb790c";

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
                        "odsRowRef", ODS_ROW_REF)));
        var validated = registry.validate(event);
        assertThat(validated.eventType()).isEqualTo("dataset.publication.committed");
        assertThat(validated.schemaVersion()).isEqualTo(1);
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

    @Test
    void validatesDwsCommittedPayloadAsVersionTwo() throws Exception {
        String publicationId = "publication-dws-meituan-001";
        String event = mapper.writeValueAsString(Map.of(
                "eventId", UUID.randomUUID().toString(),
                "eventType", "dataset.publication.committed",
                "schemaVersion", 2,
                "occurredAt", "2026-12-31T00:00:00Z",
                "createdAt", "2026-12-31T00:00:01Z",
                "producer", "platform-management",
                "subject", "publication/" + publicationId,
                "correlationId", publicationId,
                "payload", Map.of(
                        "publicationId", publicationId,
                        "datasetId", "dataset.example.dws-meituan-order-status-daily",
                        "datasetVersionId", "version-dws-meituan-001",
                        "inputManifestRef", WINDOW_REF,
                        "inputManifestDigest", WINDOW_DIGEST)));
        var validated = registry.validate(event);
        assertThat(validated.schemaVersion()).isEqualTo(2);
        assertThat(validated.payload().path("inputManifestRef").asText()).isEqualTo(WINDOW_REF);
        assertThat(validated.payload().path("inputManifestDigest").asText()).isEqualTo(WINDOW_DIGEST);
    }

    @Test
    void rejectsOdsPayloadDeclaredAsVersionTwo() throws Exception {
        // v2 要求 inputManifestRef/Digest 且 additionalProperties=false，v1 载荷无法冒充 v2。
        String event = mapper.writeValueAsString(Map.of(
                "eventId", UUID.randomUUID().toString(),
                "eventType", "dataset.publication.committed",
                "schemaVersion", 2,
                "occurredAt", "2026-12-31T00:00:00Z",
                "createdAt", "2026-12-31T00:00:01Z",
                "producer", "platform-management",
                "subject", "publication/p1",
                "correlationId", "p1",
                "payload", Map.of(
                        "publicationId", "p1",
                        "datasetId", "dataset.example.meituan-order",
                        "datasetVersionId", "v1",
                        "odsRowRef", ODS_ROW_REF)));
        assertThatThrownBy(() -> registry.validate(event))
                .isInstanceOf(EventPayloadSchemaRegistry.ContractValidationException.class)
                .hasMessage("EVENT_PAYLOAD_SCHEMA_INVALID");
    }

    @Test
    void rejectsWindowPayloadDeclaredAsVersionOne() throws Exception {
        // v1 要求 odsRowRef，因此窗口载荷不能按 v1 解析 —— 防止消费者拿旧 Schema 猜新消息。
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
                        "datasetId", "dataset.example.dws-meituan-order-status-daily",
                        "datasetVersionId", "v1",
                        "inputManifestRef", WINDOW_REF,
                        "inputManifestDigest", WINDOW_DIGEST)));
        assertThatThrownBy(() -> registry.validate(event))
                .isInstanceOf(EventPayloadSchemaRegistry.ContractValidationException.class)
                .hasMessage("EVENT_PAYLOAD_SCHEMA_INVALID");
    }

    @Test
    void rejectsNonWindowInputManifestRefInVersionTwo() throws Exception {
        String event = mapper.writeValueAsString(Map.of(
                "eventId", UUID.randomUUID().toString(),
                "eventType", "dataset.publication.committed",
                "schemaVersion", 2,
                "occurredAt", "2026-12-31T00:00:00Z",
                "createdAt", "2026-12-31T00:00:01Z",
                "producer", "platform-management",
                "subject", "publication/p1",
                "correlationId", "p1",
                "payload", Map.of(
                        "publicationId", "p1",
                        "datasetId", "dataset.example.dws-meituan-order-status-daily",
                        "datasetVersionId", "v1",
                        "inputManifestRef", ODS_ROW_REF,
                        "inputManifestDigest", WINDOW_DIGEST)));
        assertThatThrownBy(() -> registry.validate(event))
                .isInstanceOf(EventPayloadSchemaRegistry.ContractValidationException.class)
                .hasMessage("EVENT_PAYLOAD_SCHEMA_INVALID");
    }

    @Test
    void rejectsUppercaseOrShortInputManifestDigestInVersionTwo() throws Exception {
        for (String badDigest : new String[] {WINDOW_DIGEST.toUpperCase(), WINDOW_DIGEST.substring(0, 63)}) {
            String event = mapper.writeValueAsString(Map.of(
                    "eventId", UUID.randomUUID().toString(),
                    "eventType", "dataset.publication.committed",
                    "schemaVersion", 2,
                    "occurredAt", "2026-12-31T00:00:00Z",
                    "createdAt", "2026-12-31T00:00:01Z",
                    "producer", "platform-management",
                    "subject", "publication/p1",
                    "correlationId", "p1",
                    "payload", Map.of(
                            "publicationId", "p1",
                            "datasetId", "dataset.example.dws-meituan-order-status-daily",
                            "datasetVersionId", "v1",
                            "inputManifestRef", WINDOW_REF,
                            "inputManifestDigest", badDigest)));
            assertThatThrownBy(() -> registry.validate(event))
                    .as("digest=%s", badDigest)
                    .isInstanceOf(EventPayloadSchemaRegistry.ContractValidationException.class)
                    .hasMessage("EVENT_PAYLOAD_SCHEMA_INVALID");
        }
    }

    @Test
    void versionTwoExamplesMatchTheirDeclaredValidity() throws Exception {
        assertThat(validatesExample("v2.valid.example.json")).isTrue();
        assertThat(validatesExample("v2.invalid.example.json")).isFalse();
        // v1 样例仍必须原样通过，证明旧链路契约未被改动。
        assertThat(validatesExample("v1.valid.example.json", 1)).isTrue();
        assertThat(validatesExample("v1.invalid.example.json", 1)).isFalse();
    }

    private boolean validatesExample(String name) {
        return validatesExample(name, 2);
    }

    private boolean validatesExample(String name, int schemaVersion) {
        try (InputStream input = getClass().getClassLoader().getResourceAsStream(
                "schemas/events/dataset.publication.committed/" + name)) {
            JsonNode payload = mapper.readTree(input);
            String event = mapper.writeValueAsString(Map.of(
                    "eventId", UUID.randomUUID().toString(),
                    "eventType", "dataset.publication.committed",
                    "schemaVersion", schemaVersion,
                    "occurredAt", "2026-12-31T00:00:00Z",
                    "createdAt", "2026-12-31T00:00:01Z",
                    "producer", "platform-management",
                    "subject", "publication/" + payload.path("publicationId").asText(),
                    "correlationId", payload.path("publicationId").asText(),
                    "payload", payload));
            registry.validate(event);
            return true;
        } catch (EventPayloadSchemaRegistry.ContractValidationException expected) {
            return false;
        } catch (Exception exception) {
            throw new IllegalStateException(exception);
        }
    }
}
