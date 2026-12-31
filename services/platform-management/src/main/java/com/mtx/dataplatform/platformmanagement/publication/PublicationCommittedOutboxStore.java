package com.mtx.dataplatform.platformmanagement.publication;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.util.UUID;

/** Publication COMMITTED 事件 Outbox 的领取与投递状态。 */
@Repository
public class PublicationCommittedOutboxStore {

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;

    public PublicationCommittedOutboxStore(JdbcTemplate jdbc, PlatformTransactionManager transactionManager) {
        this.jdbc = jdbc;
        this.transactions = new TransactionTemplate(transactionManager);
    }

    public Claim claimNext(Duration leaseDuration) {
        return transactions.execute(status -> {
            Candidate row = jdbc.query("""
                    SELECT outbox_id, event_id, topic, kafka_key, event_payload, correlation_id
                    FROM dataset_publication_event_outbox
                    WHERE (delivery_status = 'PENDING' AND next_attempt_at <= UTC_TIMESTAMP(6))
                       OR (delivery_status = 'IN_FLIGHT' AND lease_until < UTC_TIMESTAMP(6))
                    ORDER BY outbox_id LIMIT 1 FOR UPDATE SKIP LOCKED
                    """, rs -> rs.next() ? new Candidate(rs.getLong("outbox_id"),
                    rs.getString("event_id"), rs.getString("topic"), rs.getString("kafka_key"),
                    rs.getString("event_payload"), rs.getString("correlation_id")) : null);
            if (row == null) {
                return null;
            }
            String token = UUID.randomUUID().toString();
            int changed = jdbc.update("""
                    UPDATE dataset_publication_event_outbox
                    SET delivery_status = 'IN_FLIGHT', claim_token = ?,
                        lease_until = TIMESTAMPADD(MICROSECOND, ?, UTC_TIMESTAMP(6)),
                        updated_at = UTC_TIMESTAMP(6)
                    WHERE outbox_id = ?
                    """, token, leaseDuration.toNanos() / 1_000L, row.id());
            if (changed != 1) {
                throw new IllegalStateException("PUBLICATION_OUTBOX_CLAIM_LOST");
            }
            return new Claim(row.id(), row.eventId(), row.topic(), row.kafkaKey(),
                    row.eventPayload(), row.correlationId(), token);
        });
    }

    public void markPublished(Claim claim, int partition, long offset) {
        int changed = jdbc.update("""
                UPDATE dataset_publication_event_outbox
                SET delivery_status = 'PUBLISHED', published_at = UTC_TIMESTAMP(6),
                    broker_partition = ?, broker_offset = ?, claim_token = NULL, lease_until = NULL,
                    last_error_code = NULL, updated_at = UTC_TIMESTAMP(6)
                WHERE outbox_id = ? AND delivery_status = 'IN_FLIGHT' AND claim_token = ?
                """, partition, offset, claim.id(), claim.claimToken());
        if (changed != 1) {
            throw new IllegalStateException("PUBLICATION_OUTBOX_CLAIM_FENCED");
        }
    }

    public void markRetry(Claim claim, String errorCode) {
        int changed = jdbc.update("""
                UPDATE dataset_publication_event_outbox
                SET delivery_status = 'PENDING', attempt_count = attempt_count + 1,
                    next_attempt_at = TIMESTAMPADD(SECOND, LEAST(300, POW(2, LEAST(attempt_count, 8))),
                        UTC_TIMESTAMP(6)),
                    last_error_code = ?, claim_token = NULL, lease_until = NULL, updated_at = UTC_TIMESTAMP(6)
                WHERE outbox_id = ? AND delivery_status = 'IN_FLIGHT' AND claim_token = ?
                """, errorCode, claim.id(), claim.claimToken());
        if (changed != 1) {
            throw new IllegalStateException("PUBLICATION_OUTBOX_CLAIM_FENCED");
        }
    }

    public void markQuarantined(Claim claim, String errorCode) {
        int changed = jdbc.update("""
                UPDATE dataset_publication_event_outbox
                SET delivery_status = 'QUARANTINED', last_error_code = ?, claim_token = NULL,
                    lease_until = NULL, updated_at = UTC_TIMESTAMP(6)
                WHERE outbox_id = ? AND delivery_status = 'IN_FLIGHT' AND claim_token = ?
                """, errorCode, claim.id(), claim.claimToken());
        if (changed != 1) {
            throw new IllegalStateException("PUBLICATION_OUTBOX_CLAIM_FENCED");
        }
    }

    private record Candidate(long id, String eventId, String topic, String kafkaKey,
                             String eventPayload, String correlationId) {
    }

    public record Claim(long id, String eventId, String topic, String kafkaKey,
                        String eventPayload, String correlationId, String claimToken) {
    }
}
