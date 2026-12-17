package com.mtx.dataplatform.ingestion.outbox;

import com.mtx.dataplatform.ingestion.event.BusinessEventType;
import com.mtx.dataplatform.ingestion.event.IngestionEventService;
import com.mtx.dataplatform.ingestion.event.IngestionReceipt;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.serialization.ByteArrayDeserializer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/** Proves committed legacy-format Outbox rows still drain through their original Kafka route. */
@ActiveProfiles("test")
@SpringBootTest(properties = {
        "ingestion.outbox.publisher.enabled=true",
        "ingestion.outbox.publisher.poll-delay=3600000",
        "ingestion.outbox.publisher.lease-duration=30s",
        "ingestion.outbox.publisher.send-timeout=10s",
        "ingestion.outbox.publisher.batch-size=1"
})
class IngestionOutboxLegacyKafkaIntegrationTest {
    private static final String LEGACY_TOPIC = "dp.ingestion.business-event.v1";

    @Autowired private IngestionEventService service;
    @Autowired private IngestionOutboxPublisher publisher;
    @Autowired private JdbcTemplate jdbc;
    @Value("${spring.kafka.bootstrap-servers}") private String bootstrapServers;

    private String sourceId;

    @AfterEach
    void cleanFixtures() {
        if (sourceId == null) return;
        List<String> eventIds = jdbc.query(
                "SELECT event_id FROM ingestion_record WHERE source_id = ?",
                (rs, rowNum) -> rs.getString(1), sourceId);
        for (String eventId : eventIds) {
            jdbc.update("DELETE FROM ingestion_event_outbox WHERE event_id = ?", eventId);
            jdbc.update("DELETE FROM ingestion_record WHERE event_id = ?", eventId);
        }
    }

    @Test
    void legacyOutboxRowPublishesToOriginalTopicWithOriginalKeyAndSubject() throws Exception {
        sourceId = "legacy-it-" + UUID.randomUUID().toString().replace("-", "");
        String sourceEventId = "legacy-provider-event";
        IngestionReceipt receipt = service.ingest(sourceId, "legacy-store-001", sourceEventId,
                BusinessEventType.ORDER, Instant.parse("2026-12-17T00:00:00Z"),
                "application/json", "corr-" + sourceId,
                "{\"orderId\":\"legacy-order-1\"}".getBytes(StandardCharsets.UTF_8));

        String legacyEnvelope = """
                {
                  "eventId":"%s",
                  "eventType":"ingestion.order.received",
                  "schemaVersion":1,
                  "occurredAt":"2026-12-17T00:00:00Z",
                  "createdAt":"2026-12-17T00:00:01Z",
                  "producer":"ingestion",
                  "subject":"source/%s/event/%s",
                  "correlationId":"corr-%s",
                  "causationId":null,
                  "payload":{
                    "sourceId":"%s",
                    "sourceEventId":"%s",
                    "contentType":"application/json",
                    "payloadSha256":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
                    "receivedAt":"2026-12-17T00:00:01Z",
                    "rawPayload":{"orderId":"legacy-order-1"}
                  }
                }
                """.formatted(receipt.eventId(), sourceId, sourceEventId, sourceId,
                sourceId, sourceEventId);
        jdbc.update("""
                UPDATE ingestion_event_outbox
                SET topic = ?, kafka_key = ?, event_payload = ?
                WHERE event_id = ?
                """, LEGACY_TOPIC, sourceId, legacyEnvelope, receipt.eventId());

        try (var consumer = new KafkaConsumer<String, byte[]>(consumerProperties())) {
            consumer.subscribe(List.of(LEGACY_TOPIC));
            long assignmentDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
            while (consumer.assignment().isEmpty() && System.nanoTime() < assignmentDeadline) {
                consumer.poll(Duration.ofMillis(100));
            }
            assertThat(consumer.assignment()).isNotEmpty();

            publisher.publishPending();

            ConsumerRecord<String, byte[]> received = awaitEvent(consumer, receipt.eventId());
            assertThat(received.topic()).isEqualTo(LEGACY_TOPIC);
            assertThat(received.key()).isEqualTo(sourceId);
            String json = new String(received.value(), StandardCharsets.UTF_8);
            assertThat(json).contains("\"eventType\":\"ingestion.order.received\"")
                    .contains("\"subject\":\"source/" + sourceId + "/event/" + sourceEventId + "\"")
                    .contains("\"rawPayload\":{\"orderId\":\"legacy-order-1\"}");

            assertThat(jdbc.queryForObject(
                    "SELECT delivery_status FROM ingestion_event_outbox WHERE event_id = ?",
                    String.class, receipt.eventId())).isEqualTo("PUBLISHED");
            assertThat(jdbc.queryForObject(
                    "SELECT broker_partition FROM ingestion_event_outbox WHERE event_id = ?",
                    Integer.class, receipt.eventId())).isEqualTo(received.partition());
            assertThat(jdbc.queryForObject(
                    "SELECT broker_offset FROM ingestion_event_outbox WHERE event_id = ?",
                    Long.class, receipt.eventId())).isEqualTo(received.offset());
        }
    }

    private ConsumerRecord<String, byte[]> awaitEvent(KafkaConsumer<String, byte[]> consumer, String eventId) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        while (System.nanoTime() < deadline) {
            for (ConsumerRecord<String, byte[]> record : consumer.poll(Duration.ofMillis(200))) {
                var header = record.headers().lastHeader("eventId");
                if (header != null && eventId.equals(new String(header.value(), StandardCharsets.UTF_8))) {
                    return record;
                }
            }
        }
        throw new AssertionError("Timed out waiting for legacy Ingestion Kafka event");
    }

    private Properties consumerProperties() {
        Properties properties = new Properties();
        properties.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrapServers);
        properties.put(ConsumerConfig.GROUP_ID_CONFIG, "ingestion-legacy-it-" + UUID.randomUUID());
        properties.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName());
        properties.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, ByteArrayDeserializer.class.getName());
        properties.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        properties.put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, "false");
        properties.put(ConsumerConfig.ISOLATION_LEVEL_CONFIG, "read_committed");
        return properties;
    }
}
