package com.mtx.dataplatform.ingestion.event;

import com.mtx.dataplatform.ingestion.outbox.IngestionOutboxStore;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Verifies source-instance idempotency, immutable raw bytes, and Outbox claim fencing against MySQL. */
@ActiveProfiles("test")
@SpringBootTest(properties = "ingestion.outbox.publisher.enabled=false")
class IngestionEventServiceReliabilityIntegrationTest {
    private static final String SOURCE_INSTANCE = "store-instance-001";
    @Autowired private IngestionEventService service;
    @Autowired private IngestionOutboxStore outboxStore;
    @Autowired private JdbcTemplate jdbc;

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
    void sameIdentityAndSameBytesAreIdempotentButDifferentBytesConflict() {
        sourceId = "it-" + UUID.randomUUID().toString().replace("-", "");
        String sourceEventId = "provider-event-1";
        byte[] payload = bytes();

        IngestionReceipt accepted = ingest(sourceInstance("a"), sourceEventId, BusinessEventType.ORDER, payload);
        IngestionReceipt duplicate = ingest(sourceInstance("a"), sourceEventId, BusinessEventType.ORDER, payload);

        assertThat(accepted.duplicate()).isFalse();
        assertThat(duplicate.duplicate()).isTrue();
        assertThat(duplicate.ingestionId()).isEqualTo(accepted.ingestionId());
        assertThat(duplicate.eventId()).isEqualTo(accepted.eventId());
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM ingestion_record WHERE event_id = ?", Integer.class, accepted.eventId()))
                .isEqualTo(1);
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM ingestion_event_outbox WHERE event_id = ?", Integer.class, accepted.eventId()))
                .isEqualTo(1);
        byte[] persisted = jdbc.queryForObject(
                "SELECT raw_payload FROM ingestion_record WHERE event_id = ?", byte[].class, accepted.eventId());
        assertThat(persisted).containsExactly(payload);

        assertThatThrownBy(() -> ingest(sourceInstance("a"), sourceEventId, BusinessEventType.ORDER,
                "{\"orderId\":\"order-1\",\"amount\":99.00}".getBytes(StandardCharsets.UTF_8)))
                .isInstanceOf(IngestionConflictException.class)
                .hasMessage("INGESTION_IDEMPOTENCY_CONFLICT");
    }

    @Test
    void sourceEventIdentityIsScopedBySourceInstance() {
        sourceId = "it-" + UUID.randomUUID().toString().replace("-", "");
        IngestionReceipt first = ingest(sourceInstance("a"), "same-provider-id", BusinessEventType.ORDER, bytes());
        IngestionReceipt second = ingest(sourceInstance("b"), "same-provider-id", BusinessEventType.ORDER, bytes());
        assertThat(first.ingestionId()).isNotEqualTo(second.ingestionId());
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM ingestion_record WHERE source_id = ? AND source_event_id = ?",
                Integer.class, sourceId, "same-provider-id")).isEqualTo(2);
    }

    @Test
    void concurrentSameIdentityAndSameBytesCreateOnlyOneRecordAndOutbox() throws Exception {
        sourceId = "it-" + UUID.randomUUID().toString().replace("-", "");
        String sourceEventId = "provider-concurrent-1";
        byte[] payload = bytes();
        var ready = new CountDownLatch(2);
        var start = new CountDownLatch(1);
        try (var executor = java.util.concurrent.Executors.newFixedThreadPool(2)) {
            var first = executor.submit(() -> ingestTogether(ready, start, sourceEventId, payload));
            var second = executor.submit(() -> ingestTogether(ready, start, sourceEventId, payload));
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            start.countDown();

            IngestionReceipt a = first.get(15, TimeUnit.SECONDS);
            IngestionReceipt b = second.get(15, TimeUnit.SECONDS);
            assertThat(a.eventId()).isEqualTo(b.eventId());
            assertThat(jdbc.queryForObject(
                    "SELECT COUNT(*) FROM ingestion_record WHERE source_id = ? AND source_instance_id = ? AND source_event_id = ?",
                    Integer.class, sourceId, SOURCE_INSTANCE, sourceEventId)).isEqualTo(1);
            assertThat(jdbc.queryForObject(
                    "SELECT COUNT(*) FROM ingestion_event_outbox WHERE event_id = ?",
                    Integer.class, a.eventId())).isEqualTo(1);
        }
    }

    private IngestionReceipt ingestTogether(CountDownLatch ready, CountDownLatch start,
            String sourceEventId, byte[] payload) throws InterruptedException {
        ready.countDown();
        if (!start.await(5, TimeUnit.SECONDS)) throw new IllegalStateException("Concurrent intake start timed out");
        return ingest(SOURCE_INSTANCE, sourceEventId, BusinessEventType.ORDER, payload);
    }

    @Test
    void outboxRetryKeepsEventIdentityAndExpiredClaimIsFenced() {
        sourceId = "it-" + UUID.randomUUID().toString().replace("-", "");
        IngestionReceipt receipt = ingest(SOURCE_INSTANCE, "provider-event-2", BusinessEventType.PAYMENT,
                "{\"paymentId\":\"payment-1\"}".getBytes(StandardCharsets.UTF_8));

        IngestionOutboxStore.Claim original = outboxStore.claimNext(Duration.ofMinutes(1));
        assertThat(original).isNotNull();
        assertThat(original.eventId()).isEqualTo(receipt.eventId());

        jdbc.update("""
                UPDATE ingestion_event_outbox
                SET lease_until = TIMESTAMPADD(SECOND, -1, UTC_TIMESTAMP(6))
                WHERE outbox_id = ?
                """, original.id());
        IngestionOutboxStore.Claim replacement = outboxStore.claimNext(Duration.ofMinutes(1));
        assertThat(replacement).isNotNull();
        assertThat(replacement.id()).isEqualTo(original.id());
        assertThat(replacement.claimToken()).isNotEqualTo(original.claimToken());

        assertThatThrownBy(() -> outboxStore.markPublished(original, 0, 0))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("INGESTION_OUTBOX_CLAIM_FENCED");
        outboxStore.markRetry(replacement, "BROKER_TIMEOUT");
        assertThat(jdbc.queryForObject(
                "SELECT event_id FROM ingestion_event_outbox WHERE outbox_id = ?", String.class, original.id()))
                .isEqualTo(receipt.eventId());
        assertThat(jdbc.queryForObject(
                "SELECT attempt_count FROM ingestion_event_outbox WHERE outbox_id = ?", Integer.class, original.id()))
                .isEqualTo(1);
    }

    @Test
    void orderPaymentAndRefundAreAcceptedByTheSameIntakePath() {
        sourceId = "it-" + UUID.randomUUID().toString().replace("-", "");
        assertThat(ingest(SOURCE_INSTANCE, "order-1", BusinessEventType.ORDER, bytes()).duplicate()).isFalse();
        assertThat(ingest(SOURCE_INSTANCE, "payment-1", BusinessEventType.PAYMENT, bytes()).duplicate()).isFalse();
        assertThat(ingest(SOURCE_INSTANCE, "refund-1", BusinessEventType.REFUND, bytes()).duplicate()).isFalse();
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM ingestion_record WHERE source_id = ?", Integer.class, sourceId))
                .isEqualTo(3);
    }

    @Test
    void rawPayloadReferenceResolvesTheOriginalBytesAndDigest() {
        sourceId = "it-" + UUID.randomUUID().toString().replace("-", "");
        byte[] original = bytes();
        IngestionReceipt receipt = ingest(SOURCE_INSTANCE, "raw-ref-1", BusinessEventType.ORDER, original);
        IngestionEventService.RawPayload resolved = service.loadRawPayload(receipt.ingestionId());
        assertThat(resolved.bytes()).containsExactly(original);
        assertThat(resolved.sha256()).isEqualTo(jdbc.queryForObject(
                "SELECT payload_sha256 FROM ingestion_record WHERE ingestion_id = ?", String.class, receipt.ingestionId()));
    }

    private IngestionReceipt ingest(String instance, String sourceEventId, BusinessEventType type, byte[] payload) {
        return service.ingest(sourceId, instance, sourceEventId, type, Instant.parse("2026-12-17T00:00:00Z"),
                "application/json; charset=utf-8", "corr-" + sourceEventId, payload);
    }

    private static String sourceInstance(String suffix) {
        return SOURCE_INSTANCE + "-" + suffix;
    }

    private static byte[] bytes() {
        return "{\"id\":\"sample\"}".getBytes(StandardCharsets.UTF_8);
    }
}
