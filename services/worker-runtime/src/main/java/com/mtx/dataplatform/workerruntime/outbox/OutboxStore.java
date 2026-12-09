package com.mtx.dataplatform.workerruntime.outbox;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.util.UUID;

/** Claims rows with MySQL row locks; claim tokens fence completion by expired publishers. */
@Repository
public class OutboxStore {
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;

    public OutboxStore(JdbcTemplate jdbc, TransactionTemplate transactions) {
        this.jdbc = jdbc;
        this.transactions = transactions;
    }

    public Claim claimNext(Duration leaseDuration) {
        return transactions.execute(status -> {
            Candidate candidate = jdbc.query("""
                    SELECT outbox_id, event_id, event_type, task_id, event_payload
                    FROM worker_event_outbox
                    WHERE (delivery_status = 'PENDING' AND next_attempt_at <= UTC_TIMESTAMP(6))
                       OR (delivery_status = 'IN_FLIGHT' AND lease_until < UTC_TIMESTAMP(6))
                    ORDER BY outbox_id
                    LIMIT 1
                    FOR UPDATE SKIP LOCKED
                    """, rs -> rs.next() ? new Candidate(rs.getLong("outbox_id"),
                    rs.getString("event_id"), rs.getString("event_type"), rs.getString("task_id"),
                    rs.getString("event_payload")) : null);
            if (candidate == null) return null;
            String token = UUID.randomUUID().toString();
            int changed = jdbc.update("""
                    UPDATE worker_event_outbox
                    SET delivery_status = 'IN_FLIGHT', claim_token = ?,
                        lease_until = TIMESTAMPADD(MICROSECOND, ?, UTC_TIMESTAMP(6)),
                        updated_at = UTC_TIMESTAMP(6)
                    WHERE outbox_id = ?
                    """, token, leaseDuration.toNanos() / 1_000L, candidate.id());
            if (changed != 1) throw new IllegalStateException("OUTBOX_CLAIM_LOST");
            return new Claim(candidate.id(), candidate.eventId(), candidate.eventType(),
                    candidate.taskId(), candidate.eventPayload(), token);
        });
    }

    public void markSent(Claim claim, int partition, long offset) {
        int changed = jdbc.update("""
                UPDATE worker_event_outbox
                SET delivery_status = 'SENT', broker_partition = ?, broker_offset = ?,
                    published_at = UTC_TIMESTAMP(6), updated_at = UTC_TIMESTAMP(6),
                    claim_token = NULL, lease_until = NULL, last_error_code = NULL
                WHERE outbox_id = ? AND delivery_status = 'IN_FLIGHT' AND claim_token = ?
                """, partition, offset, claim.id(), claim.claimToken());
        if (changed != 1) throw new IllegalStateException("OUTBOX_SENT_CLAIM_FENCED");
    }

    public void markRetry(Claim claim, String errorCode) {
        jdbc.update("""
                UPDATE worker_event_outbox
                SET delivery_status = 'PENDING', attempt_count = attempt_count + 1,
                    next_attempt_at = TIMESTAMPADD(SECOND,
                        LEAST(60, POW(2, LEAST(attempt_count, 6))), UTC_TIMESTAMP(6)),
                    last_error_code = ?, updated_at = UTC_TIMESTAMP(6),
                    claim_token = NULL, lease_until = NULL
                WHERE outbox_id = ? AND delivery_status = 'IN_FLIGHT' AND claim_token = ?
                """, errorCode, claim.id(), claim.claimToken());
    }

    private record Candidate(long id, String eventId, String eventType, String taskId, String eventPayload) {}
    public record Claim(long id, String eventId, String eventType, String taskId,
                        String eventPayload, String claimToken) {}
}
