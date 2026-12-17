package com.mtx.dataplatform.taskcontrol.ingestion;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.taskcontrol.execution.KafkaRecordIdentityResolver;
import com.mtx.dataplatform.taskcontrol.execution.TaskExecutionConsumerRetryService;
import com.mtx.dataplatform.taskcontrol.execution.TaskExecutionService;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.kafka.support.Acknowledgment;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.doAnswer;

/**
 * Ingestion Kafka Consumer 的双执行器租约接管集成测试。
 *
 * 使用真实 Retry Ledger、Ingestion 业务服务和 Task Control 数据库事务，
 * 并发调用两个独立 Consumer adapter 实例，验证过期租约的旧执行者不能产生业务副作用。
 * 本测试不模拟 Kafka Broker 的分区 rebalance 或真实 offset commit。
 */
@ActiveProfiles("test")
@SpringBootTest(properties = "task-control.outbox.publisher.enabled=false")
class IngestionRecordAcceptedKafkaConsumerIntegrationTest {

    private static final String TOPIC = "dp.ingestion.record-accepted.v1";
    private static final String CONSUMER_GROUP = "task-control.ingestion-record-accepted";
    private static final String PIPELINE_ID = "6f3d3e1a-8a53-4e6b-9a8e-cc1f2a8e4a01";

    @Autowired private ObjectMapper objectMapper;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private TransactionTemplate transaction;
    @Autowired private TaskExecutionService taskExecutionService;
    @Autowired private TaskExecutionConsumerRetryService retryService;

    @Test
    void staleConsumerCannotCreateInboxTaskOrOutboxAfterLeaseTakeover() throws Exception {
        String suffix = UUID.randomUUID().toString().replace("-", "");
        String eventId = UUID.randomUUID().toString();
        String recordId = UUID.randomUUID().toString();
        String taskType = "C302C_FENCE_" + suffix.substring(0, 16);
        String correlationId = "c302c-fence-" + suffix.substring(0, 24);
        long offset = Math.abs(UUID.randomUUID().getLeastSignificantBits());
        var identity = new TaskExecutionConsumerRetryService.RecordIdentity(
                CONSUMER_GROUP, "c302c-cluster-" + suffix, "c302c-topic-" + suffix,
                TOPIC, 0, offset, eventId);

        byte[] message = """
                {"eventId":"%s","eventType":"ingestion.record.accepted","schemaVersion":1,
                 "correlationId":"%s","payload":{
                 "ingestionRecordId":"%s","sourceId":"pos","sourceInstanceId":"store-c302c",
                 "sourceEventId":"source-%s",
                 "payloadSha256":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
                 "rawPayloadRef":"ingestion-record/%s/raw-payload"}}
                """.formatted(eventId, correlationId, recordId, suffix, recordId)
                .getBytes(StandardCharsets.UTF_8);

        var routes = new IngestionSourceRoutes();
        routes.setRoutes(Map.of("pos", new IngestionSourceRoutes.Route(PIPELINE_ID, "v1", taskType)));
        var pipelineClient = mock(PipelineVersionClient.class);
        var identityResolver = mock(KafkaRecordIdentityResolver.class);
        var deadLetterService = mock(com.mtx.dataplatform.taskcontrol.execution.TaskExecutionDeadLetterService.class);
        var physicalIdentity = new KafkaRecordIdentityResolver.KafkaPhysicalIdentity(
                identity.sourceClusterId(), identity.sourceTopicId());
        when(identityResolver.resolve(TOPIC)).thenReturn(physicalIdentity);

        var consumerAAtPipelineLookup = new CountDownLatch(1);
        var releaseConsumerA = new CountDownLatch(1);
        doAnswer(invocation -> {
            if ("c302c-consumer-a".equals(Thread.currentThread().getName())) {
                consumerAAtPipelineLookup.countDown();
                if (!releaseConsumerA.await(10, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("C302C_TEST_GATE_TIMEOUT");
                }
            }
            return null;
        }).when(pipelineClient).requirePublished(PIPELINE_ID, "v1");

        var ingestionService = new IngestionRecordAcceptedService(objectMapper, jdbc, transaction,
                taskExecutionService, pipelineClient, routes, retryService);
        var consumerA = new IngestionRecordAcceptedKafkaConsumer(objectMapper, identityResolver,
                retryService, ingestionService, deadLetterService,
                "dp.ingestion.record-accepted-dead-letter.v1", "consumer-a", 5, Duration.ofMinutes(2));
        var consumerB = new IngestionRecordAcceptedKafkaConsumer(objectMapper, identityResolver,
                retryService, ingestionService, deadLetterService,
                "dp.ingestion.record-accepted-dead-letter.v1", "consumer-b", 5, Duration.ofMinutes(2));

        Acknowledgment acknowledgmentA = mock(Acknowledgment.class);
        Acknowledgment acknowledgmentB = mock(Acknowledgment.class);
        var record = new ConsumerRecord<String, byte[]>(TOPIC, 0, offset, null, message);
        ExecutorService executor = Executors.newSingleThreadExecutor(
                runnable -> new Thread(runnable, "c302c-consumer-a"));
        Future<?> staleConsumerFuture = null;

        try {
            // A 先领取 token=1，并停在 Pipeline 前置校验处，尚未进入 Inbox/Task 事务。
            staleConsumerFuture = executor.submit(() -> consumerA.consume(record, acknowledgmentA));
            assertThat(consumerAAtPipelineLookup.await(10, TimeUnit.SECONDS)).isTrue();

            // 推进数据库租约时间，避免 sleep；B 随后接管并完整提交真实业务事务。
            jdbc.update("""
                    UPDATE task_execution_consumer_retry
                    SET lease_expires_at = DATE_SUB(UTC_TIMESTAMP(6), INTERVAL 1 SECOND)
                    WHERE consumer_group_id = ? AND source_cluster_id = ? AND source_topic_id = ?
                      AND source_partition = ? AND source_offset = ?
                    """, identity.consumerGroupId(), identity.sourceClusterId(), identity.sourceTopicId(),
                    identity.sourcePartition(), identity.sourceOffset());

            consumerB.consume(record, acknowledgmentB);
            verify(acknowledgmentB).acknowledge();

            // B 已完成 Inbox、Task、Attempt、Context、Outbox 和 Retry Ledger 提交后，再放行 A。
            releaseConsumerA.countDown();
            assertThatThrownBy(() -> staleConsumerFuture.get(10, TimeUnit.SECONDS))
                    .isInstanceOf(ExecutionException.class)
                    .hasCauseInstanceOf(IllegalStateException.class)
                    .satisfies(failure -> assertThat(failure.getCause())
                            .hasMessage("RETRY_CLAIM_TOKEN_STALE"));

            verify(acknowledgmentA, never()).acknowledge();

            Map<String, Object> ledger = jdbc.queryForMap("""
                    SELECT processing_status, claim_token, attempt_count
                    FROM task_execution_consumer_retry
                    WHERE consumer_group_id = ? AND source_cluster_id = ? AND source_topic_id = ?
                      AND source_partition = ? AND source_offset = ?
                    """, identity.consumerGroupId(), identity.sourceClusterId(), identity.sourceTopicId(),
                    identity.sourcePartition(), identity.sourceOffset());
            assertThat(ledger.get("processing_status")).isEqualTo("PROCESSED");
            assertThat(ledger.get("claim_token")).isEqualTo(2L);
            assertThat(ledger.get("attempt_count")).isEqualTo(2);

            Map<String, Object> inbox = jdbc.queryForMap("""
                    SELECT task_id, disposition FROM task_ingestion_event_inbox WHERE event_id = ?
                    """, eventId);
            String taskId = (String) inbox.get("task_id");
            assertThat(inbox.get("disposition")).isEqualTo("TASK_CREATED");
            assertThat(count("SELECT COUNT(*) FROM task_ingestion_event_inbox WHERE event_id = ?", eventId)).isEqualTo(1);
            assertThat(count("SELECT COUNT(*) FROM task_instance WHERE task_id = ? AND task_type = ?", taskId, taskType)).isEqualTo(1);
            assertThat(count("SELECT COUNT(*) FROM task_attempt WHERE task_id = ?", taskId)).isEqualTo(1);
            assertThat(count("SELECT COUNT(*) FROM task_execution_context_snapshot WHERE task_id = ?", taskId)).isEqualTo(1);
            assertThat(count("SELECT COUNT(*) FROM task_execution_request_outbox WHERE correlation_id = ?", correlationId)).isEqualTo(1);
        } finally {
            releaseConsumerA.countDown();
            if (staleConsumerFuture != null) {
                try {
                    staleConsumerFuture.get(10, TimeUnit.SECONDS);
                } catch (Exception ignored) {
                    // 测试断言已检查预期的 stale-token 异常；此处只确保线程结束后再清理数据。
                }
            }
            executor.shutdownNow();

            String taskId = jdbc.queryForObject(
                    "SELECT task_id FROM task_ingestion_event_inbox WHERE event_id = ?",
                    String.class, eventId);
            if (taskId != null) {
                jdbc.update("DELETE FROM task_execution_request_outbox WHERE correlation_id = ?", correlationId);
                jdbc.update("DELETE FROM task_execution_context_snapshot WHERE task_id = ?", taskId);
                jdbc.update("DELETE FROM task_attempt WHERE task_id = ?", taskId);
                jdbc.update("DELETE FROM task_instance WHERE task_id = ?", taskId);
            }
            jdbc.update("DELETE FROM task_ingestion_event_inbox WHERE event_id = ?", eventId);
            jdbc.update("""
                    DELETE FROM task_execution_consumer_retry
                    WHERE consumer_group_id = ? AND source_cluster_id = ? AND source_topic_id = ?
                      AND source_partition = ? AND source_offset = ?
                    """, identity.consumerGroupId(), identity.sourceClusterId(), identity.sourceTopicId(),
                    identity.sourcePartition(), identity.sourceOffset());
        }
    }

    private int count(String sql, Object... args) {
        return jdbc.queryForObject(sql, Integer.class, args);
    }
}
