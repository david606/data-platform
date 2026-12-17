package com.mtx.dataplatform.taskcontrol.execution;

import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.header.Header;
import org.apache.kafka.common.header.internals.RecordHeader;
import org.apache.kafka.common.header.internals.RecordHeaders;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.HexFormat;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;

/**
 * <pre>
 * Task Execution Dead Letter 转发服务
 * 用途：将超过重试上限的 Kafka 原始记录可靠转发到 DLT，并持久化 Broker 确认事实。
 * 1. 保留原始 Key、Value 和必要 Headers，不重新构造业务事件。
 * 2. 只有 Broker 确认写入且本地 DLT Ledger 记录成功后，消费者才可确认源 Offset。
 * 3. 使用转发租约避免多个实例重复并发发送；崩溃恢复依赖持久化 Ledger。
 * </pre>
 */
@Service
public class TaskExecutionDeadLetterService {

    private static final Duration FORWARDING_LEASE = Duration.ofMinutes(1);
    private static final long SEND_TIMEOUT_SECONDS = 15;

    private final JdbcTemplate jdbcTemplate;
    private final TransactionTemplate transactionTemplate;
    private final KafkaTemplate<String, byte[]> kafkaTemplate;
    private final String topic;
    private final String leaseOwner;

    /**
     * <pre>
     * 构造 DLT 转发服务
     * 用途：注入 DLT Ledger、Kafka Producer 和转发目标配置。
     * </pre>
     */
    public TaskExecutionDeadLetterService(
            JdbcTemplate jdbcTemplate,
            TransactionTemplate transactionTemplate,
            KafkaTemplate<String, byte[]> kafkaTemplate,
            @Value("${task-control.kafka.dlt.topic:dp.task.execution-dead-letter.v1}") String topic,
            @Value("${task-control.kafka.consumer-instance-id:${HOSTNAME:task-control}}") String leaseOwner) {
        this.jdbcTemplate = jdbcTemplate;
        this.transactionTemplate = transactionTemplate;
        this.kafkaTemplate = kafkaTemplate;
        this.topic = topic;
        this.leaseOwner = leaseOwner;
    }

    /**
     * <pre>
     * 转发死信记录
     * 用途：将达到重试上限的原始 Kafka 记录可靠写入 DLT。
     * 1. 返回 true 表示记录已确认或本次完成 Broker 确认与 Ledger 持久化。
     * 2. 返回 false 表示其他有效转发 Claim 正持有该记录，本次未完成转发。
     * </pre>
     */
    public boolean forward(
            ConsumerRecord<String, byte[]> source,
            TaskExecutionConsumerRetryService.RecordIdentity identity,
            String failureCategory,
            String errorCode) {
        return forward(source, identity, failureCategory, errorCode, topic);
    }

    /**
     * <pre>
     * 将源记录转发到指定的 DLT Topic
     * 用途：复用物理身份、租约和确认账本，同时隔离不同消费链路的死信流。
     * </pre>
     */
    public boolean forward(
            ConsumerRecord<String, byte[]> source,
            TaskExecutionConsumerRetryService.RecordIdentity identity,
            String failureCategory,
            String errorCode,
            String targetTopic) {
        if (targetTopic == null || targetTopic.isBlank() || targetTopic.length() > 249) {
            throw new IllegalArgumentException("Invalid DLT target topic");
        }
        String dltRecordId = dltRecordId(identity);
        Claim claim = claim(identity, dltRecordId);
        if (claim.confirmed()) {
            return true;
        }
        if (!claim.acquired()) {
            return false;
        }

        try {
            RecordHeaders headers = copyHeaders(source);
            addHeader(headers, "x-dp-dlt-record-id", dltRecordId);
            addHeader(headers, "x-dp-dlt-consumer-group", identity.consumerGroupId());
            addHeader(headers, "x-dp-dlt-source-cluster-id", identity.sourceClusterId());
            addHeader(headers, "x-dp-dlt-source-topic-id", identity.sourceTopicId());
            addHeader(headers, "x-dp-dlt-source-topic", identity.sourceTopic());
            addHeader(headers, "x-dp-dlt-source-partition", Integer.toString(identity.sourcePartition()));
            addHeader(headers, "x-dp-dlt-source-offset", Long.toString(identity.sourceOffset()));
            addHeader(headers, "x-dp-dlt-failure-category", failureCategory);
            addHeader(headers, "x-dp-dlt-error-code", errorCode);
            if (identity.eventId() != null) {
                addHeader(headers, "x-dp-dlt-event-id", identity.eventId());
            }

            ProducerRecord<String, byte[]> dltRecord = new ProducerRecord<>(
                    targetTopic, null, null, source.key(), source.value(), headers);
            var metadata = kafkaTemplate.send(dltRecord)
                    .get(SEND_TIMEOUT_SECONDS, TimeUnit.SECONDS);

            int updated = transactionTemplate.execute(status -> jdbcTemplate.update("""
                    UPDATE task_execution_dead_letter
                    SET forwarding_status = 'CONFIRMED', lease_owner = NULL,
                        lease_expires_at = NULL, broker_topic = ?, broker_partition = ?,
                        broker_offset = ?, last_error_code = NULL,
                        confirmed_at = UTC_TIMESTAMP(6), updated_at = UTC_TIMESTAMP(6)
                    WHERE consumer_group_id = ? AND source_cluster_id = ? AND source_topic_id = ?
                      AND source_partition = ? AND source_offset = ?
                      AND forwarding_status = 'PROCESSING' AND claim_token = ?
                    """, metadata.getRecordMetadata().topic(), metadata.getRecordMetadata().partition(),
                    metadata.getRecordMetadata().offset(), identity.consumerGroupId(),
                    identity.sourceClusterId(), identity.sourceTopicId(), identity.sourcePartition(),
                    identity.sourceOffset(), claim.claimToken()));
            if (updated != 1) {
                throw new IllegalStateException("DLT_FORWARDING_CLAIM_LOST_AFTER_BROKER_CONFIRMATION");
            }
            return true;
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            releaseForRetry(identity, claim.claimToken(), "DLT_FORWARDING_INTERRUPTED");
            throw new IllegalStateException("DLT_FORWARDING_INTERRUPTED", exception);
        } catch (ExecutionException | java.util.concurrent.TimeoutException exception) {
            releaseForRetry(identity, claim.claimToken(), "DLT_BROKER_CONFIRMATION_FAILED");
            throw new IllegalStateException("DLT_BROKER_CONFIRMATION_FAILED", exception);
        } catch (RuntimeException exception) {
            releaseForRetry(identity, claim.claimToken(), safeCode(exception));
            throw exception;
        }
    }

    /**
     * <pre>
     * 领取 DLT 转发租约
     * 用途：通过 DLT Ledger 行锁和 Claim Token 防止多个实例并发转发同一源记录。
     * </pre>
     */
    private Claim claim(TaskExecutionConsumerRetryService.RecordIdentity identity, String dltRecordId) {
        return transactionTemplate.execute(status -> {
            jdbcTemplate.update("""
                    INSERT IGNORE INTO task_execution_dead_letter (
                        consumer_group_id, source_cluster_id, source_topic_id, source_topic,
                        source_partition, source_offset, event_id, dlt_record_id,
                        forwarding_status, forwarding_attempt_count, claim_token,
                        created_at, updated_at
                    ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, 'PENDING', 0, 0,
                              UTC_TIMESTAMP(6), UTC_TIMESTAMP(6))
                    """, identity.consumerGroupId(), identity.sourceClusterId(), identity.sourceTopicId(),
                    identity.sourceTopic(), identity.sourcePartition(), identity.sourceOffset(),
                    identity.eventId(), dltRecordId);

            DltRow row = jdbcTemplate.queryForObject("""
                    SELECT forwarding_status, forwarding_attempt_count, claim_token,
                           (lease_expires_at > UTC_TIMESTAMP(6)) AS lease_active
                    FROM task_execution_dead_letter
                    WHERE consumer_group_id = ? AND source_cluster_id = ? AND source_topic_id = ?
                      AND source_partition = ? AND source_offset = ?
                    FOR UPDATE
                    """, (rs, rowNum) -> new DltRow(rs.getString("forwarding_status"),
                    rs.getInt("forwarding_attempt_count"), rs.getLong("claim_token"),
                    rs.getBoolean("lease_active")), identity.consumerGroupId(),
                    identity.sourceClusterId(), identity.sourceTopicId(),
                    identity.sourcePartition(), identity.sourceOffset());
            if ("CONFIRMED".equals(row.status())) {
                return new Claim(true, false, row.claimToken());
            }
            if ("PROCESSING".equals(row.status()) && row.leaseActive()) {
                return new Claim(false, false, row.claimToken());
            }

            long nextToken = Math.addExact(row.claimToken(), 1L);
            jdbcTemplate.update("""
                    UPDATE task_execution_dead_letter
                    SET forwarding_status = 'PROCESSING', forwarding_attempt_count = ?,
                        claim_token = ?, lease_owner = ?,
                        lease_expires_at = DATE_ADD(UTC_TIMESTAMP(6), INTERVAL ? MICROSECOND),
                        updated_at = UTC_TIMESTAMP(6)
                    WHERE consumer_group_id = ? AND source_cluster_id = ? AND source_topic_id = ?
                      AND source_partition = ? AND source_offset = ?
                    """, Math.addExact(row.attemptCount(), 1), nextToken, leaseOwner,
                    FORWARDING_LEASE.toNanos() / 1_000L, identity.consumerGroupId(),
                    identity.sourceClusterId(), identity.sourceTopicId(),
                    identity.sourcePartition(), identity.sourceOffset());
            return new Claim(false, true, nextToken);
        });
    }

    /**
     * <pre>
     * 释放失败的 DLT 转发租约
     * 用途：记录本次发送失败并允许后续实例在重试时间到达后重新领取。
     * </pre>
     */
    private void releaseForRetry(TaskExecutionConsumerRetryService.RecordIdentity identity,
                                 long claimToken, String errorCode) {
        transactionTemplate.executeWithoutResult(status -> jdbcTemplate.update("""
                UPDATE task_execution_dead_letter
                SET forwarding_status = 'PENDING', lease_owner = NULL,
                    lease_expires_at = NULL, last_error_code = ?, updated_at = UTC_TIMESTAMP(6)
                WHERE consumer_group_id = ? AND source_cluster_id = ? AND source_topic_id = ?
                  AND source_partition = ? AND source_offset = ?
                  AND forwarding_status = 'PROCESSING' AND claim_token = ?
                """, errorCode, identity.consumerGroupId(), identity.sourceClusterId(),
                identity.sourceTopicId(), identity.sourcePartition(), identity.sourceOffset(), claimToken));
    }

    /**
     * <pre>
     * 复制源 Kafka Headers
     * 用途：在死信转发时保留源记录已有的 Header 信息。
     * </pre>
     */
    private static RecordHeaders copyHeaders(ConsumerRecord<String, byte[]> source) {
        RecordHeaders headers = new RecordHeaders();
        for (Header header : source.headers()) {
            headers.add(new RecordHeader(header.key(),
                    header.value() == null ? null : header.value().clone()));
        }
        return headers;
    }

    /**
     * <pre>
     * 添加 DLT 诊断 Header
     * 用途：将 UTF-8 编码的来源身份或失败诊断附加到待发送的 DLT 记录。
     * </pre>
     */
    private static void addHeader(RecordHeaders headers, String name, String value) {
        headers.add(new RecordHeader(name, value.getBytes(StandardCharsets.UTF_8)));
    }

    /**
     * <pre>
     * 生成 DLT 记录稳定标识
     * 用途：根据源 Kafka 物理记录身份生成可重复计算的 DLT Record ID。
     * </pre>
     */
    private static String dltRecordId(TaskExecutionConsumerRetryService.RecordIdentity identity) {
        String canonical = identity.consumerGroupId() + "/" + identity.sourceClusterId() + "/"
                + identity.sourceTopicId() + "/" + identity.sourcePartition() + "/" + identity.sourceOffset();
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(canonical.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception exception) {
            throw new IllegalStateException("SHA256_UNAVAILABLE", exception);
        }
    }

    /**
     * <pre>
     * 提取安全错误码
     * 用途：将异常转换为可持久化的有限长度错误标识，避免写入不受控异常文本。
     * </pre>
     */
    private static String safeCode(RuntimeException exception) {
        String message = exception.getMessage();
        return message != null && message.matches("[A-Z][A-Z0-9_.-]{0,127}")
                ? message : "DLT_FORWARDING_ERROR";
    }

    /**
     * <pre>
     * DLT Ledger 行快照
     * 用途：承载转发状态、尝试次数、Claim Token 和租约是否有效。
     * </pre>
     */
    private record DltRow(String status, int attemptCount, long claimToken, boolean leaseActive) {
    }

    /**
     * <pre>
     * DLT 转发领取结果
     * 用途：标识记录是否已确认、是否成功领取以及本次 Claim Token。
     * </pre>
     */
    private record Claim(boolean confirmed, boolean acquired, long claimToken) {
    }
}
