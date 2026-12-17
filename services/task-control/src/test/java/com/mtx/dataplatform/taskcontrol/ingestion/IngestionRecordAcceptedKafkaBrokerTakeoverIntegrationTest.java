package com.mtx.dataplatform.taskcontrol.ingestion;

import org.apache.kafka.clients.admin.AdminClient;
import org.apache.kafka.clients.admin.AdminClientConfig;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.consumer.OffsetAndMetadata;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.ByteArraySerializer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doAnswer;

/**
 * 通过真实 Kafka Broker 验证未提交记录在消费组 rebalance 后由新消费者接管。
 *
 * 测试直接使用 KafkaConsumer 驱动生产消费适配器，保留真实 Broker 分区分配、
 * 物理记录身份、Retry Ledger、业务事务和 Offset commit；仅隔离 Pipeline 远程查询。
 */
@ActiveProfiles("test")
@SpringBootTest(properties = {
        "task-control.outbox.publisher.enabled=false",
        "task-control.kafka.metadata-timeout=5s"
})
class IngestionRecordAcceptedKafkaBrokerTakeoverIntegrationTest {

    private static final String TOPIC = "dp.c302c.round3.takeover." + UUID.randomUUID().toString().replace("-", "");
    private static final String CONSUMER_GROUP = "task-control.c302c.round3." + UUID.randomUUID().toString().replace("-", "");
    private static final String PIPELINE_ID = "6f3d3e1a-8a53-4e6b-9a8e-cc1f2a8e4a01";
    private static final String BOOTSTRAP_SERVERS =
            System.getenv().getOrDefault("KAFKA_BOOTSTRAP_SERVERS", "127.0.0.1:19092");

    @Autowired private IngestionRecordAcceptedKafkaConsumer ingestionConsumer;
    @Autowired private IngestionSourceRoutes sourceRoutes;
    @Autowired private JdbcTemplate jdbc;

    @MockitoBean private PipelineVersionClient pipelineVersionClient;

    @DynamicPropertySource
    static void brokerTestProperties(DynamicPropertyRegistry registry) {
        registry.add("task-control.kafka.ingestion-listener.topic", () -> TOPIC);
        registry.add("task-control.kafka.ingestion-listener.group-id", () -> CONSUMER_GROUP);
        registry.add("task-control.kafka.retry.lease-duration", () -> "2s");
    }

    @BeforeAll
    static void createIsolatedTopic() throws Exception {
        try (AdminClient admin = adminClient()) {
            admin.createTopics(List.of(new NewTopic(TOPIC, 1, (short) 1)))
                    .all().get(20, TimeUnit.SECONDS);
        }
    }

    @AfterAll
    static void deleteIsolatedTopic() throws Exception {
        try (AdminClient admin = adminClient()) {
            admin.deleteTopics(Set.of(TOPIC)).all().get(20, TimeUnit.SECONDS);
        }
    }

    @Test
    void brokerRebalanceFencesOldConsumerAndOnlyNewConsumerCommitsOffset() throws Exception {
        String suffix = UUID.randomUUID().toString().replace("-", "");
        String eventId = UUID.randomUUID().toString();
        String recordId = UUID.randomUUID().toString();
        String taskType = "C302C_BROKER_" + suffix.substring(0, 16).toUpperCase();
        String correlationId = "c302c-broker-" + suffix.substring(0, 24);
        sourceRoutes.setRoutes(Map.of("pos",
                new IngestionSourceRoutes.Route(PIPELINE_ID, "v1", taskType)));

        byte[] message = """
                {"eventId":"%s","eventType":"ingestion.record.accepted","schemaVersion":1,
                 "correlationId":"%s","payload":{
                 "ingestionRecordId":"%s","sourceId":"pos","sourceInstanceId":"store-c302c-r3",
                 "sourceEventId":"broker-%s",
                 "payloadSha256":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
                 "rawPayloadRef":"ingestion-record/%s/raw-payload"}}
                """.formatted(eventId, correlationId, recordId, suffix, recordId)
                .getBytes(StandardCharsets.UTF_8);

        CountDownLatch consumerAAtPipeline = new CountDownLatch(1);
        CountDownLatch consumerBAtPipeline = new CountDownLatch(1);
        CountDownLatch releaseA = new CountDownLatch(1);
        CountDownLatch releaseB = new CountDownLatch(1);
        doAnswer(invocation -> {
            boolean isA = Thread.currentThread().getName().equals("c302c-broker-consumer-a");
            CountDownLatch entered = isA ? consumerAAtPipeline : consumerBAtPipeline;
            CountDownLatch release = isA ? releaseA : releaseB;
            entered.countDown();
            if (!release.await(40, TimeUnit.SECONDS)) {
                throw new IllegalStateException("C302C_BROKER_TEST_GATE_TIMEOUT");
            }
            return null;
        }).when(pipelineVersionClient).requirePublished(PIPELINE_ID, "v1");

        AtomicInteger threadNumber = new AtomicInteger();
        ExecutorService consumers = Executors.newFixedThreadPool(2, runnable -> {
            Thread thread = new Thread(runnable);
            thread.setName(threadNumber.getAndIncrement() == 0
                    ? "c302c-broker-consumer-a" : "c302c-broker-consumer-b");
            return thread;
        });
        AtomicReference<ConsumerRecord<String, byte[]>> firstRecord = new AtomicReference<>();
        Future<ConsumerRecord<String, byte[]>> futureA = null;
        Future<ConsumerRecord<String, byte[]>> futureB = null;

        try {
            try (KafkaProducer<String, byte[]> producer = new KafkaProducer<>(producerProperties())) {
                producer.send(new ProducerRecord<>(TOPIC, eventId, message))
                        .get(15, TimeUnit.SECONDS);
            }

            futureA = consumers.submit(() -> pollAndProcess("a", firstRecord));
            assertThat(consumerAAtPipeline.await(20, TimeUnit.SECONDS))
                    .as("consumer A must receive the source record and hold its processing call")
                    .isTrue();

            // B 加入同一真实消费组；A 在 Pipeline 调用处不再 poll，超过 max.poll.interval 后 Broker 重平衡。
            futureB = consumers.submit(() -> pollAndProcess("b"));
            assertThat(consumerBAtPipeline.await(35, TimeUnit.SECONDS))
                    .as("consumer B must receive the uncommitted record after broker rebalance")
                    .isTrue();

            ConsumerRecord<String, byte[]> recordA = firstRecord.get();
            assertThat(recordA).isNotNull();
            assertThat(count("""
                    SELECT COUNT(*) FROM task_execution_consumer_retry
                    WHERE consumer_group_id = ? AND source_topic = ? AND source_partition = ?
                      AND source_offset = ? AND processing_status = 'PROCESSING'
                      AND claim_token = 2 AND attempt_count = 2
                    """, CONSUMER_GROUP, TOPIC, recordA.partition(), recordA.offset())).isEqualTo(1);
            assertNoBusinessSideEffects(eventId, correlationId);
            assertOffsetNotCommitted(recordA);

            // A 的旧处理线程恢复后必须在业务事务的 Claim Token 校验处被 fencing。
            releaseA.countDown();
            assertFutureFailsStale(futureA);
            assertNoBusinessSideEffects(eventId, correlationId);
            assertOffsetNotCommitted(recordA);

            // 只有 B 可以提交业务事务并确认源 Offset。
            releaseB.countDown();
            ConsumerRecord<String, byte[]> recordB = futureB.get(30, TimeUnit.SECONDS);
            assertThat(recordB.topic()).isEqualTo(recordA.topic());
            assertThat(recordB.partition()).isEqualTo(recordA.partition());
            assertThat(recordB.offset()).isEqualTo(recordA.offset());

            TopicPartition partition = new TopicPartition(TOPIC, recordB.partition());
            try (AdminClient admin = adminClient()) {
                OffsetAndMetadata committed = admin.listConsumerGroupOffsets(CONSUMER_GROUP)
                        .partitionsToOffsetAndMetadata().get(20, TimeUnit.SECONDS).get(partition);
                assertThat(committed).isNotNull();
                assertThat(committed.offset()).isEqualTo(recordB.offset() + 1);
            }

            Map<String, Object> ledger = jdbc.queryForMap("""
                    SELECT processing_status, claim_token, attempt_count
                    FROM task_execution_consumer_retry
                    WHERE consumer_group_id = ? AND source_topic = ? AND source_partition = ?
                      AND source_offset = ?
                    """, CONSUMER_GROUP, TOPIC, recordB.partition(), recordB.offset());
            assertThat(ledger.get("processing_status")).isEqualTo("PROCESSED");
            assertThat(((Number) ledger.get("claim_token")).longValue()).isEqualTo(2L);
            assertThat(((Number) ledger.get("attempt_count")).intValue()).isEqualTo(2);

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
            releaseA.countDown();
            releaseB.countDown();
            for (Future<?> future : new Future<?>[] { futureA, futureB }) {
                if (future != null) {
                    try { future.get(45, TimeUnit.SECONDS); }
                    catch (Exception ignored) { /* 失败路径由主测试断言报告；此处确保消费者线程退出。 */ }
                }
            }
            consumers.shutdownNow();
            cleanup(eventId, correlationId);
        }
    }

    private ConsumerRecord<String, byte[]> pollAndProcess(
            String consumerName, AtomicReference<ConsumerRecord<String, byte[]>> observed) {
        try (KafkaConsumer<String, byte[]> consumer = new KafkaConsumer<>(consumerProperties())) {
            consumer.subscribe(List.of(TOPIC));
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(40);
            while (System.nanoTime() < deadline) {
                var records = consumer.poll(Duration.ofMillis(200));
                for (ConsumerRecord<String, byte[]> record : records) {
                    observed.set(record);
                    ingestionConsumer.consume(record, () -> consumer.commitSync(Map.of(
                            new TopicPartition(record.topic(), record.partition()),
                            new OffsetAndMetadata(record.offset() + 1))));
                    return record;
                }
            }
            throw new IllegalStateException("C302C_BROKER_RECORD_POLL_TIMEOUT_" + consumerName);
        }
    }

    private ConsumerRecord<String, byte[]> pollAndProcess(String consumerName) {
        return pollAndProcess(consumerName, new AtomicReference<>());
    }

    private void assertFutureFailsStale(Future<?> future) throws Exception {
        try {
            future.get(25, TimeUnit.SECONDS);
            throw new AssertionError("stale consumer unexpectedly completed");
        } catch (ExecutionException expected) {
            assertThat(expected.getCause()).hasMessageContaining("RETRY_CLAIM_TOKEN_STALE");
        }
    }

    private void assertNoBusinessSideEffects(String eventId, String correlationId) {
        assertThat(count("SELECT COUNT(*) FROM task_ingestion_event_inbox WHERE event_id = ?", eventId)).isZero();
        assertThat(count("SELECT COUNT(*) FROM task_execution_request_outbox WHERE correlation_id = ?", correlationId)).isZero();
    }

    private void assertOffsetNotCommitted(ConsumerRecord<String, byte[]> record) throws Exception {
        try (AdminClient admin = adminClient()) {
            OffsetAndMetadata committed = admin.listConsumerGroupOffsets(CONSUMER_GROUP)
                    .partitionsToOffsetAndMetadata().get(15, TimeUnit.SECONDS)
                    .get(new TopicPartition(TOPIC, record.partition()));
            assertThat(committed).isNull();
        }
    }

    private void cleanup(String eventId, String correlationId) {
        var taskIds = jdbc.queryForList(
                "SELECT task_id FROM task_ingestion_event_inbox WHERE event_id = ?", String.class, eventId);
        if (!taskIds.isEmpty()) {
            String taskId = taskIds.get(0);
            jdbc.update("DELETE FROM task_execution_request_outbox WHERE correlation_id = ?", correlationId);
            jdbc.update("DELETE FROM task_execution_context_snapshot WHERE task_id = ?", taskId);
            jdbc.update("DELETE FROM task_attempt WHERE task_id = ?", taskId);
            jdbc.update("DELETE FROM task_instance WHERE task_id = ?", taskId);
        }
        jdbc.update("DELETE FROM task_ingestion_event_inbox WHERE event_id = ?", eventId);
        jdbc.update("DELETE FROM task_execution_consumer_retry WHERE consumer_group_id = ?", CONSUMER_GROUP);
    }

    private int count(String sql, Object... args) {
        return jdbc.queryForObject(sql, Integer.class, args);
    }

    private static Properties consumerProperties() {
        Properties properties = new Properties();
        properties.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, BOOTSTRAP_SERVERS);
        properties.put(ConsumerConfig.GROUP_ID_CONFIG, CONSUMER_GROUP);
        properties.put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, "false");
        properties.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        properties.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName());
        properties.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG,
                org.apache.kafka.common.serialization.ByteArrayDeserializer.class.getName());
        properties.put(ConsumerConfig.MAX_POLL_INTERVAL_MS_CONFIG, "4000");
        properties.put(ConsumerConfig.SESSION_TIMEOUT_MS_CONFIG, "6000");
        properties.put(ConsumerConfig.HEARTBEAT_INTERVAL_MS_CONFIG, "1000");
        properties.put(ConsumerConfig.PARTITION_ASSIGNMENT_STRATEGY_CONFIG,
                org.apache.kafka.clients.consumer.RangeAssignor.class.getName());
        return properties;
    }

    private static Properties producerProperties() {
        Properties properties = new Properties();
        properties.put(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, BOOTSTRAP_SERVERS);
        properties.put(ProducerConfig.ACKS_CONFIG, "all");
        properties.put(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class.getName());
        properties.put(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, ByteArraySerializer.class.getName());
        return properties;
    }

    private static AdminClient adminClient() {
        return AdminClient.create(Map.of(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, BOOTSTRAP_SERVERS));
    }
}
