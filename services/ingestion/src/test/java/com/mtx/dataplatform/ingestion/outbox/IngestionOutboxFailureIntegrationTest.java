package com.mtx.dataplatform.ingestion.outbox;

import com.mtx.dataplatform.ingestion.event.BusinessEventType;
import com.mtx.dataplatform.ingestion.event.IngestionEventService;
import com.mtx.dataplatform.ingestion.event.IngestionReceipt;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Verifies that a broker send failure retries publication without losing the
 * already-committed intake record or changing its event identity.
 */
@ActiveProfiles("test")
@SpringBootTest(properties = {
        "ingestion.outbox.publisher.enabled=true",
        "ingestion.outbox.publisher.poll-delay=3600000",
        "ingestion.outbox.publisher.send-timeout=1s",
        "ingestion.outbox.publisher.batch-size=1"
})
class IngestionOutboxFailureIntegrationTest {
    @Autowired private IngestionEventService service;
    @Autowired private IngestionOutboxPublisher publisher;
    @Autowired private JdbcTemplate jdbc;

    @MockitoBean private KafkaTemplate<String, byte[]> kafka;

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
    void brokerSendFailureKeepsCommittedIntakeRecordAndRetriesSameEvent() {
        sourceId = "failure-it-" + UUID.randomUUID().toString().replace("-", "");
        byte[] rawPayload = "{\\"orderId\\":\\"failure-order-1\\"}".getBytes(StandardCharsets.UTF_8);
        IngestionReceipt receipt = service.ingest(sourceId, "provider-failure-1", BusinessEventType.ORDER,
                Instant.parse("2026-12-17T00:00:00Z"), "application/json",
                "corr-failure-" + sourceId, rawPayload);

        when(kafka.send(any(ProducerRecord.class))).thenReturn(CompletableFuture.failedFuture(
                new IllegalStateException("simulated broker send failure")));

        publisher.publishPending();

        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM ingestion_record WHERE event_id = ?", Integer.class, receipt.eventId()))
                .isEqualTo(1);
        byte[] persistedPayload = jdbc.queryForObject(
                "SELECT raw_payload FROM ingestion_record WHERE event_id = ?", byte[].class, receipt.eventId());
        assertThat(persistedPayload).containsExactly(rawPayload);

        assertThat(jdbc.queryForObject(
                "SELECT event_id FROM ingestion_event_outbox WHERE event_id = ?", String.class, receipt.eventId()))
                .isEqualTo(receipt.eventId());
        assertThat(jdbc.queryForObject(
                "SELECT delivery_status FROM ingestion_event_outbox WHERE event_id = ?",
                String.class, receipt.eventId())).isEqualTo("PENDING");
        assertThat(jdbc.queryForObject(
                "SELECT attempt_count FROM ingestion_event_outbox WHERE event_id = ?",
                Integer.class, receipt.eventId())).isEqualTo(1);
        verify(kafka).send(any(ProducerRecord.class));
    }
}
