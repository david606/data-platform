package com.mtx.dataplatform.workerruntime.executionrequest;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.TaskExecutionRequestedPayload;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.security.MessageDigest;
import java.util.HexFormat;

/**
 * 持久化 Worker 自己负责的执行请求事实。
 * Inbox 与 registration 一起提交；本服务从不更新 Task Control 的状态。
 */
@Service
public class ExecutionRequestRegistrationService {
    private final JdbcTemplate jdbc;
    private final ObjectMapper objectMapper;

    public ExecutionRequestRegistrationService(JdbcTemplate jdbc, ObjectMapper objectMapper) {
        this.jdbc = jdbc;
        this.objectMapper = objectMapper;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public RegistrationOutcome register(
            String eventId, String eventType, int schemaVersion, String correlationId,
            String topic, int partition, long offset, byte[] rawMessage,
            TaskExecutionRequestedPayload payload) {
        String digest = sha256(rawMessage);
        var existingEvent = jdbc.query("""
                SELECT payload_sha256 FROM worker_execution_request_inbox WHERE event_id = ?
                """, rs -> rs.next() ? rs.getString(1) : null, eventId);
        if (existingEvent != null) {
            if (existingEvent.equals(digest)) {
                verifyDuplicateRegistration(eventId, payload.taskId(), payload.attemptId());
                return RegistrationOutcome.DUPLICATE;
            }
            quarantine(topic, partition, offset, eventId, "EVENT_ID_PAYLOAD_CONFLICT",
                    rawMessage, digest);
            return RegistrationOutcome.QUARANTINED;
        }

        var existingAttempt = jdbc.query("""
                SELECT event_id FROM worker_execution_registration
                WHERE task_id = ? AND attempt_id = ?
                """, rs -> rs.next() ? rs.getString(1) : null,
                payload.taskId(), payload.attemptId());
        if (existingAttempt != null) {
            // 在 READ_COMMITTED 隔离级别下，一个并发投递可能先通过第一次 Inbox 读取，
            // 那时胜出的那个事务还没提交，随后才在这里观察到它的 Registration。
            // 如果该 Registration 属于同一个事件，则必须在核对已提交的 Inbox 摘要
            // 与完整 Work Item 之后，才能判定为重复。
            if (existingAttempt.equals(eventId)) {
                var committedDigest = jdbc.query("""
                        SELECT payload_sha256 FROM worker_execution_request_inbox
                        WHERE event_id = ?
                        """, rs -> rs.next() ? rs.getString(1) : null, eventId);
                if (committedDigest == null) {
                    throw new IllegalStateException(
                            "EXECUTION_REQUEST_DUPLICATE_REGISTRATION_INCOMPLETE");
                }
                if (!committedDigest.equals(digest)) {
                    quarantine(topic, partition, offset, eventId, "EVENT_ID_PAYLOAD_CONFLICT",
                            rawMessage, digest);
                    return RegistrationOutcome.QUARANTINED;
                }
                verifyDuplicateRegistration(eventId, payload.taskId(), payload.attemptId());
                return RegistrationOutcome.DUPLICATE;
            }
            quarantine(topic, partition, offset, eventId,
                    "EXECUTION_ATTEMPT_AUTHORIZATION_CONFLICT", rawMessage, digest);
            return RegistrationOutcome.QUARANTINED;
        }

        String snapshot;
        try {
            snapshot = objectMapper.writeValueAsString(payload);
        } catch (Exception exception) {
            throw new IllegalStateException("EXECUTION_CONTEXT_SERIALIZATION_FAILED", exception);
        }

        try {
            jdbc.update("""
                    INSERT INTO worker_execution_request_inbox
                        (event_id, event_type, schema_version, correlation_id, task_id, attempt_id,
                         payload_sha256, raw_message, source_topic, source_partition, source_offset,
                         received_at, processing_status)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, UTC_TIMESTAMP(6), 'REGISTERED')
                    """, eventId, eventType, schemaVersion, correlationId, payload.taskId(),
                    payload.attemptId(), digest, rawMessage, topic, partition, offset);
        } catch (DuplicateKeyException concurrentInsert) {
            // 并发的多次投递可能都在对方插入之前观察到「没有 inbox 行」。
            // 唯一约束 event_id 会选出一个胜出者；落败方只有在确认胜出者已提交
            // 完整 registration 之后，才可以确认这条消息。
            var committedDigest = jdbc.query("""
                    SELECT payload_sha256 FROM worker_execution_request_inbox
                    WHERE event_id = ?
                    """, rs -> rs.next() ? rs.getString(1) : null, eventId);
            if (committedDigest == null) {
                // 另一个唯一约束（例如 task/attempt 冲突）不属于幂等重复，
                // 必须保留正常的重试处理。
                throw concurrentInsert;
            }
            if (!committedDigest.equals(digest)) {
                quarantine(topic, partition, offset, eventId, "EVENT_ID_PAYLOAD_CONFLICT",
                        rawMessage, digest);
                return RegistrationOutcome.QUARANTINED;
            }
            verifyDuplicateRegistration(eventId, payload.taskId(), payload.attemptId());
            return RegistrationOutcome.DUPLICATE;
        }

        jdbc.update("""
                INSERT INTO worker_execution_registration
                    (task_id, attempt_id, event_id, fencing_token, pipeline_id, pipeline_version,
                     execution_context, registration_status, registered_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, 'REGISTERED', UTC_TIMESTAMP(6))
                """, payload.taskId(), payload.attemptId(), eventId, payload.fencingToken(),
                payload.pipelineId(), payload.pipelineVersion(), snapshot);

        // Registration 是不可变的授权快照；Work Item 是可以被独立领取的执行队列条目。
        // 二者必须在同一个时刻一起可见。
        Long registrationId = jdbc.queryForObject("""
                SELECT registration_id FROM worker_execution_registration
                WHERE task_id = ? AND attempt_id = ? AND event_id = ?
                """, Long.class, payload.taskId(), payload.attemptId(), eventId);
        if (registrationId == null) {
            throw new IllegalStateException("EXECUTION_REGISTRATION_ID_MISSING");
        }
        jdbc.update("""
                INSERT INTO worker_execution_work_item
                    (task_id, attempt_id, registration_id, work_status, available_at,
                     claim_generation, created_at, updated_at)
                VALUES (?, ?, ?, 'READY', UTC_TIMESTAMP(6), 0, UTC_TIMESTAMP(6), UTC_TIMESTAMP(6))
                """, payload.taskId(), payload.attemptId(), registrationId);

        return RegistrationOutcome.REGISTERED;
    }

    /**
     * 只有当最初那次投递的完整 registration 事务仍然存在且内部一致时，
     * 重复到达的 Kafka 事件才可以被安全确认。
     */
    private void verifyDuplicateRegistration(String eventId, String taskId, String attemptId) {
        var rows = jdbc.queryForList("""
                SELECT r.registration_id, r.task_id AS registration_task_id,
                       r.attempt_id AS registration_attempt_id, r.event_id AS registration_event_id,
                       w.work_item_id, w.task_id AS work_item_task_id,
                       w.attempt_id AS work_item_attempt_id, w.registration_id AS work_item_registration_id
                FROM worker_execution_registration r
                LEFT JOIN worker_execution_work_item w ON w.registration_id = r.registration_id
                WHERE r.event_id = ?
                """, eventId);
        if (rows.size() != 1) {
            throw new IllegalStateException("EXECUTION_REQUEST_DUPLICATE_REGISTRATION_INCOMPLETE");
        }
        var row = rows.getFirst();
        boolean consistent = taskId.equals(row.get("registration_task_id"))
                && attemptId.equals(row.get("registration_attempt_id"))
                && eventId.equals(row.get("registration_event_id"))
                && row.get("work_item_id") != null
                && taskId.equals(row.get("work_item_task_id"))
                && attemptId.equals(row.get("work_item_attempt_id"))
                && row.get("registration_id").equals(row.get("work_item_registration_id"));
        // Work Item 缺失意味着最初那次原子 registration 事务并不完整；
        // 字段不匹配则说明既有 Work Item 已被破坏。
        if (row.get("work_item_id") == null) {
            throw new IllegalStateException("EXECUTION_REQUEST_DUPLICATE_REGISTRATION_INCOMPLETE");
        }
        if (!consistent) {
            throw new IllegalStateException("EXECUTION_REQUEST_DUPLICATE_WORK_ITEM_INCONSISTENT");
        }
    }

    @Transactional
    public void quarantineInvalid(
            String topic, int partition, long offset, String eventId,
            String errorCode, byte[] rawMessage) {
        quarantine(topic, partition, offset, eventId, errorCode, rawMessage, sha256(rawMessage));
    }

    private void quarantine(String topic, int partition, long offset, String eventId,
                            String errorCode, byte[] rawMessage, String digest) {
        jdbc.update("""
                INSERT IGNORE INTO worker_execution_request_quarantine
                    (source_topic, source_partition, source_offset, event_id, error_code,
                     payload_sha256, raw_message, quarantined_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, UTC_TIMESTAMP(6))
                """, topic, partition, offset, eventId, errorCode, digest, rawMessage);
    }

    private static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (Exception exception) {
            throw new IllegalStateException("SHA256_UNAVAILABLE", exception);
        }
    }

    public enum RegistrationOutcome { REGISTERED, DUPLICATE, QUARANTINED }
}
