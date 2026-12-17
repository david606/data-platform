package com.mtx.dataplatform.taskcontrol.execution;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * <pre>
 * Kafka 消费重试账本集成测试
 * 用途：验证记录领取、租约过期接管、Claim Token fencing 和最大重试次数处理。
 * 1. 旧 Claim Token 不得完成新领取者的任务。
 * 2. 超过重试上限进入 DLT_PENDING，不允许静默丢弃源记录。
 * </pre>
 */
@ActiveProfiles("test")
@SpringBootTest
class TaskExecutionConsumerRetryServiceIntegrationTest {

    @Autowired
    private TaskExecutionConsumerRetryService retryService;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private TransactionTemplate transactionTemplate;

    private final List<TaskExecutionConsumerRetryService.RecordIdentity> identities = new ArrayList<>();

    @AfterEach
    void cleanFixtures() {
        for (var identity : identities) {
            jdbcTemplate.update("""
                    DELETE FROM task_execution_consumer_retry
                    WHERE consumer_group_id = ? AND source_cluster_id = ? AND source_topic_id = ?
                      AND source_partition = ? AND source_offset = ?
                    """, identity.consumerGroupId(), identity.sourceClusterId(), identity.sourceTopicId(),
                    identity.sourcePartition(), identity.sourceOffset());
        }
    }

    /**


     * <pre>


     * 验证重试次数和 Claim Token 持久化递增


     * 用途：确认失败重试增加 attempt_count，并为下一次领取分配新的 Claim Token。


     * </pre>


     */


    /**
     * <pre>
     * 验证失败状态与重试时间在服务实例重建后仍可恢复
     * 用途：模拟消费者进程重启，通过新服务实例读取数据库台账，确认失败诊断、尝试次数和退避时间没有丢失。
     * </pre>
     */
    @Test
    void shouldPersistRetryScheduleAcrossServiceRecreation() {
        var identity = identity();
        var first = retryService.claim(identity, "consumer-before-restart", Duration.ofMinutes(1), 5);
        assertThat(first.status()).isEqualTo("CLAIMED");

        Duration retryDelay = Duration.ofMinutes(5);
        retryService.markRetry(identity, first.claimToken(), "DEPENDENCY", "UPSTREAM_TIMEOUT",
                retryDelay, 5);

        // 新建服务对象模拟进程重启；权威恢复状态必须来自 MySQL，而非原服务实例内存。
        var restartedService = new TaskExecutionConsumerRetryService(jdbcTemplate, transactionTemplate);
        var persisted = jdbcTemplate.queryForMap("""
                SELECT attempt_count, processing_status, next_attempt_at,
                       first_failed_at, last_failure_category, last_error_code
                FROM task_execution_consumer_retry
                WHERE consumer_group_id = ? AND source_cluster_id = ? AND source_topic_id = ?
                  AND source_partition = ? AND source_offset = ?
                """, identity.consumerGroupId(), identity.sourceClusterId(), identity.sourceTopicId(),
                identity.sourcePartition(), identity.sourceOffset());

        assertThat(persisted.get("attempt_count")).isEqualTo(1);
        assertThat(persisted.get("processing_status")).isEqualTo("RETRY_WAIT");
        assertThat(persisted.get("next_attempt_at")).isNotNull();
        assertThat(persisted.get("first_failed_at")).isNotNull();
        assertThat(persisted.get("last_failure_category")).isEqualTo("DEPENDENCY");
        assertThat(persisted.get("last_error_code")).isEqualTo("UPSTREAM_TIMEOUT");
        assertThat(jdbcTemplate.queryForObject("""
                SELECT next_attempt_at > UTC_TIMESTAMP(6)
                FROM task_execution_consumer_retry
                WHERE consumer_group_id = ? AND source_cluster_id = ? AND source_topic_id = ?
                  AND source_partition = ? AND source_offset = ?
                """, Boolean.class, identity.consumerGroupId(), identity.sourceClusterId(),
                identity.sourceTopicId(), identity.sourcePartition(), identity.sourceOffset())).isTrue();

        var beforeDue = restartedService.claim(identity, "consumer-after-restart", Duration.ofMinutes(1), 5);
        assertThat(beforeDue.status()).isEqualTo("NOT_DUE");
        assertThat(beforeDue.attemptCount()).isEqualTo(1);
        assertThat(beforeDue.claimToken()).isEqualTo(first.claimToken());

        jdbcTemplate.update("""
                UPDATE task_execution_consumer_retry
                SET next_attempt_at = DATE_SUB(UTC_TIMESTAMP(6), INTERVAL 1 SECOND)
                WHERE consumer_group_id = ? AND source_cluster_id = ? AND source_topic_id = ?
                  AND source_partition = ? AND source_offset = ?
                """, identity.consumerGroupId(), identity.sourceClusterId(), identity.sourceTopicId(),
                identity.sourcePartition(), identity.sourceOffset());

        var afterDue = restartedService.claim(identity, "consumer-after-restart", Duration.ofMinutes(1), 5);
        assertThat(afterDue.status()).isEqualTo("CLAIMED");
        assertThat(afterDue.attemptCount()).isEqualTo(2);
        assertThat(afterDue.claimToken()).isEqualTo(first.claimToken() + 1);
    }

    @Test
    void shouldPersistAttemptCountAndIncrementClaimTokenOnRetry() {
        var identity = identity();
        var first = retryService.claim(identity, "consumer-a", Duration.ofMinutes(1), 5);
        assertThat(first.status()).isEqualTo("CLAIMED");
        assertThat(first.claimToken()).isEqualTo(1L);
        assertThat(first.attemptCount()).isEqualTo(1);

        var concurrent = retryService.claim(identity, "consumer-b", Duration.ofMinutes(1), 5);
        assertThat(concurrent.status()).isEqualTo("BUSY");
        assertThat(concurrent.claimToken()).isEqualTo(1L);

        retryService.markRetry(identity, first.claimToken(), "DEPENDENCY", "UPSTREAM_TIMEOUT",
                Duration.ZERO, 5);
        var second = retryService.claim(identity, "consumer-b", Duration.ofMinutes(1), 5);
        assertThat(second.status()).isEqualTo("CLAIMED");
        assertThat(second.claimToken()).isEqualTo(2L);
        assertThat(second.attemptCount()).isEqualTo(2);
    }

    /**


     * <pre>


     * 验证租约接管后旧消费者被 fencing


     * 用途：确认新消费者接管过期租约后，旧 Claim Token 无法再完成处理。


     * </pre>


     */


    @Test
    void shouldFenceAnExpiredConsumerAfterLeaseTakeover() {
        var identity = identity();
        var first = retryService.claim(identity, "consumer-a", Duration.ofMinutes(1), 5);
        jdbcTemplate.update("""
                UPDATE task_execution_consumer_retry
                SET lease_expires_at = DATE_SUB(UTC_TIMESTAMP(6), INTERVAL 1 SECOND)
                WHERE consumer_group_id = ? AND source_cluster_id = ? AND source_topic_id = ?
                  AND source_partition = ? AND source_offset = ?
                """, identity.consumerGroupId(), identity.sourceClusterId(), identity.sourceTopicId(),
                identity.sourcePartition(), identity.sourceOffset());

        var takeover = retryService.claim(identity, "consumer-b", Duration.ofMinutes(1), 5);
        assertThat(takeover.status()).isEqualTo("CLAIMED");
        assertThat(takeover.claimToken()).isEqualTo(2L);

        assertThatThrownBy(() -> retryService.markRetry(
                identity, first.claimToken(), "DEPENDENCY", "UPSTREAM_TIMEOUT", Duration.ZERO, 5))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("RETRY_CLAIM_TOKEN_STALE");
    }

    /**
     * <pre>
     * 验证租约接管后旧 Claim 无法提交业务事务
     * 用途：覆盖真正的业务事务 fencing，而不只验证旧消费者无法写入重试失败状态。
     * </pre>
     */
    @Test
    void shouldFenceStaleClaimFromCommittingBusinessTransactionAfterLeaseTakeover() {
        var identity = identity();
        var first = retryService.claim(identity, "consumer-a", Duration.ofMinutes(1), 5);
        assertThat(first.status()).isEqualTo("CLAIMED");

        // 使用数据库时间推进租约到期，避免依赖测试线程 sleep 和机器时钟。
        jdbcTemplate.update("""
                UPDATE task_execution_consumer_retry
                SET lease_expires_at = DATE_SUB(UTC_TIMESTAMP(6), INTERVAL 1 SECOND)
                WHERE consumer_group_id = ? AND source_cluster_id = ? AND source_topic_id = ?
                  AND source_partition = ? AND source_offset = ?
                """, identity.consumerGroupId(), identity.sourceClusterId(), identity.sourceTopicId(),
                identity.sourcePartition(), identity.sourceOffset());

        var takeover = retryService.claim(identity, "consumer-b", Duration.ofMinutes(1), 5);
        assertThat(takeover.status()).isEqualTo("CLAIMED");
        assertThat(takeover.claimToken()).isEqualTo(first.claimToken() + 1);

        // 旧消费者即使迟到进入业务事务，也必须在任何业务写入前被拒绝。
        assertThatThrownBy(() -> transactionTemplate.executeWithoutResult(status -> {
            retryService.assertClaimCurrentInTransaction(identity, first.claimToken());
            retryService.markProcessedInTransaction(identity, first.claimToken());
        }))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("RETRY_CLAIM_TOKEN_STALE");

        var afterStaleAttempt = jdbcTemplate.queryForMap("""
                SELECT processing_status, claim_token, attempt_count
                FROM task_execution_consumer_retry
                WHERE consumer_group_id = ? AND source_cluster_id = ? AND source_topic_id = ?
                  AND source_partition = ? AND source_offset = ?
                """, identity.consumerGroupId(), identity.sourceClusterId(), identity.sourceTopicId(),
                identity.sourcePartition(), identity.sourceOffset());
        assertThat(afterStaleAttempt.get("processing_status")).isEqualTo("PROCESSING");
        assertThat(afterStaleAttempt.get("claim_token")).isEqualTo(takeover.claimToken());
        assertThat(afterStaleAttempt.get("attempt_count")).isEqualTo(2);

        // 只有接管者持有的新 Token 可以完成账本事务。
        transactionTemplate.executeWithoutResult(status -> {
            retryService.assertClaimCurrentInTransaction(identity, takeover.claimToken());
            retryService.markProcessedInTransaction(identity, takeover.claimToken());
        });
        assertThat(jdbcTemplate.queryForObject("""
                SELECT processing_status FROM task_execution_consumer_retry
                WHERE consumer_group_id = ? AND source_cluster_id = ? AND source_topic_id = ?
                  AND source_partition = ? AND source_offset = ?
                """, String.class, identity.consumerGroupId(), identity.sourceClusterId(),
                identity.sourceTopicId(), identity.sourcePartition(), identity.sourceOffset()))
                .isEqualTo("PROCESSED");
    }

    /**


     * <pre>


     * 验证达到最大尝试次数后进入 DLT_PENDING


     * 用途：确认最后一次失败不再发放新尝试，并将物理记录转入待死信状态。


     * </pre>


     */


    @Test
    void shouldMoveFinalFailedAttemptToDltWithoutStartingAnotherAttempt() {
        var identity = identity();
        var first = retryService.claim(identity, "consumer-a", Duration.ofMinutes(1), 1);
        retryService.markRetry(identity, first.claimToken(), "PERMANENT", "INVALID_RECORD",
                Duration.ZERO, 1);

        var next = retryService.claim(identity, "consumer-b", Duration.ofMinutes(1), 1);
        assertThat(next.status()).isEqualTo("DLT_PENDING");
        assertThat(next.attemptCount()).isEqualTo(1);
        assertThat(next.claimToken()).isEqualTo(first.claimToken());
    }

    /**


     * <pre>


     * 验证 Claim 完成必须处于业务事务内


     * 用途：确认重试账本完成操作与 Inbox/Task 业务处理共享事务边界。


     * </pre>


     */


    @Test
    void shouldCompleteOnlyInsideTheBusinessTransaction() {
        var identity = identity();
        var claim = retryService.claim(identity, "consumer-a", Duration.ofMinutes(1), 5);

        assertThatThrownBy(() -> retryService.markProcessedInTransaction(identity, claim.claimToken()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("Retry ledger completion must join the business transaction");

        transactionTemplate.executeWithoutResult(status -> {
            retryService.assertClaimCurrentInTransaction(identity, claim.claimToken());
            retryService.markProcessedInTransaction(identity, claim.claimToken());
        });

        var redelivery = retryService.claim(identity, "consumer-b", Duration.ofMinutes(1), 5);
        assertThat(redelivery.status()).isEqualTo("ALREADY_PROCESSED");
    }

    /**
     * <pre>
     * 创建 Kafka 物理记录重试身份
     * 用途：返回固定 Consumer Group、Cluster、Topic、Partition、Offset 和 Event ID 组合，用于测试重试账本键。
     * </pre>
     */
    private TaskExecutionConsumerRetryService.RecordIdentity identity() {
        String suffix = UUID.randomUUID().toString();
        var identity = new TaskExecutionConsumerRetryService.RecordIdentity(
                "task-control.task-execution-succeeded",
                "cluster-" + suffix,
                "topic-" + suffix,
                "dp.task.execution-succeeded.v1",
                0,
                (UUID.randomUUID().getLeastSignificantBits() & Long.MAX_VALUE),
                "event-" + suffix);
        identities.add(identity);
        return identity;
    }
}
