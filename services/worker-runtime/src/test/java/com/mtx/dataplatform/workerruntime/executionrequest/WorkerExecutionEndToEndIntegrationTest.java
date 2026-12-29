package com.mtx.dataplatform.workerruntime.executionrequest;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.PlatformEventEnvelope;
import com.mtx.dataplatform.contracts.TaskExecutionRequestedPayload;
import org.apache.kafka.clients.admin.AdminClient;
import org.apache.kafka.clients.admin.AdminClientConfig;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.header.Headers;
import org.apache.kafka.common.header.internals.RecordHeader;
import org.apache.kafka.common.serialization.ByteArrayDeserializer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/** 演练真实的 Kafka、MySQL、Runner 与 Outbox 发布链路。 */
@ActiveProfiles("test")
@SpringBootTest(properties = {
        "spring.kafka.listener.auto-startup=true",
        "spring.kafka.listener.concurrency=1",
        "worker-runtime.kafka.consumer.execution-requested-topic=dp.task.execution-requested.it.v1",
        "worker-runtime.kafka.consumer.execution-requested-group=worker-runtime.task-execution-requested-e2e",
        "worker-runtime.outbox.publisher.enabled=true",
        "worker-runtime.outbox.publisher.poll-delay=50",
        "worker-runtime.outbox.publisher.lease-duration=10s",
        "worker-runtime.outbox.publisher.send-timeout=5s"
})
class WorkerExecutionEndToEndIntegrationTest {

    /**
     * <pre>
     * 显式覆盖 Runner 相关配置，使其不受开发者 Shell 环境变量影响。
     *
     * 为什么不能只用 @SpringBootTest(properties=...)：
     * Spring 属性源优先级中 systemEnvironment 高于 @SpringBootTest 的 properties。
     * 开发者若为本地 POC 执行 export 过 WORKER_RUNTIME_RUNNER_TARGET_TASK_ID 等变量，
     * 本测试的 runner.enabled=true 会被环境变量覆盖，Runner 被固定到某个已完成的
     * Task 而领取不到本测试新建的任务，最终等待结果超时。
     *
     * @DynamicPropertySource 注册的属性源优先级高于 systemEnvironment，
     * 因此这里显式写入本测试需要的 Runner 行为，测试不再依赖外部 Shell 状态。
     * 生产配置不受影响：本方法只作用于该测试的 ApplicationContext。
     * </pre>
     */
    @DynamicPropertySource
    static void pinRunnerConfiguration(DynamicPropertyRegistry registry) {
        registry.add("worker-runtime.executor.mock.enabled", () -> "false");
        registry.add("worker-runtime.runner.enabled", () -> "true");
        registry.add("worker-runtime.runner.poll-delay", () -> "50ms");
        registry.add("worker-runtime.runner.max-concurrency", () -> "1");
        registry.add("worker-runtime.runner.lease-duration", () -> "10s");
        registry.add("worker-runtime.runner.heartbeat-interval", () -> "2s");
        registry.add("worker-runtime.runner.shutdown-timeout", () -> "10s");
        // 空串表示不限定目标：本测试必须能领取自己刚创建的任务。
        registry.add("worker-runtime.runner.target-task-id", () -> "");
        registry.add("worker-runtime.runner.target-attempt-id", () -> "");
        registry.add("worker-runtime.runner.max-claims", () -> "");
        // 覆盖空的 WORKER_INGESTION_TOKEN：无令牌时 Runner 在写 result 前失败。
        registry.add("worker-runtime.input.ingestion.service-token", () -> "worker-it-ingestion-token");
    }
    private static final String REQUEST_TOPIC = "dp.task.execution-requested.it.v1";
    private static final String RESULT_TOPIC = "dp.task.execution-succeeded.v1";
    private static final String INGRESS_GROUP = "worker-runtime.task-execution-requested-e2e";

    @Autowired private KafkaTemplate<String, byte[]> kafkaTemplate;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private JdbcTemplate jdbc;
    @Value("${spring.kafka.bootstrap-servers}") private String bootstrapServers;

    private static final Path OUTPUT_ROOT = createOutputRoot();

    @DynamicPropertySource
    static void ingestionEndpoint(DynamicPropertyRegistry registry) {
        registry.add("worker-runtime.input.ingestion.base-url", TestIngestionRawPayloadServer::start);
        registry.add("worker-runtime.output.root", () -> OUTPUT_ROOT.toString());
    }

    @AfterAll
    static void stopIngestionEndpoint() {
        TestIngestionRawPayloadServer.stop();
        try (var paths = Files.walk(OUTPUT_ROOT)) {
            paths.sorted(java.util.Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (java.io.IOException exception) {
                    throw new java.io.UncheckedIOException(exception);
                }
            });
        } catch (java.io.IOException exception) {
            throw new java.io.UncheckedIOException(exception);
        }
    }

    private static Path createOutputRoot() {
        try {
            return Files.createTempDirectory("worker-runtime-e2e-output-");
        } catch (java.io.IOException exception) {
            throw new ExceptionInInitializerError(exception);
        }
    }

    private String taskId;
    private String eventId;

    @AfterEach
    void cleanup() {
        if (taskId == null) return;
        jdbc.update("DELETE FROM worker_execution_work_item WHERE task_id = ?", taskId);
        jdbc.update("DELETE FROM worker_execution_result WHERE task_id = ?", taskId);
        jdbc.update("DELETE FROM worker_event_outbox WHERE task_id = ?", taskId);
        jdbc.update("DELETE FROM worker_execution_registration WHERE task_id = ?", taskId);
        if (eventId != null) jdbc.update(
                "DELETE FROM worker_execution_request_inbox WHERE event_id = ?", eventId);
    }

    @Test
    void shouldExecuteKafkaRequestAndPublishFencedResultEndToEnd() throws Exception {
        String suffix = UUID.randomUUID().toString().replace("-", "");
        taskId = "runner-e2e-" + suffix;
        String attemptId = "attempt-" + suffix;
        eventId = UUID.randomUUID().toString();
        String correlationId = "runner-e2e-" + suffix;

        var input = TestIngestionRawPayloadServer.register(
                "{\"order_id\":\"ORDER-E2E-" + suffix + "\"}");
        var payload = new TaskExecutionRequestedPayload(
                taskId, attemptId, 1L, "PIPELINE_EXECUTION",
                "pipeline-e2e", "v1",
                List.of(new TaskExecutionRequestedPayload.ImmutableReference(input.ref(), input.digest())),
                List.of());
        var envelope = new PlatformEventEnvelope<>(
                eventId, "task.execution.requested", 1,
                Instant.now(), Instant.now(), "task-control", "task/" + taskId,
                correlationId, null, payload);
        byte[] raw = objectMapper.writeValueAsBytes(envelope);
        var request = new ProducerRecord<String, byte[]>(REQUEST_TOPIC, taskId, raw);
        addHeaders(request.headers(), eventId, correlationId);
        var metadata = kafkaTemplate.send(request).get(10, TimeUnit.SECONDS).getRecordMetadata();

        awaitCount("SELECT COUNT(*) FROM worker_execution_request_inbox WHERE event_id = ?", eventId, 1);
        awaitCount("SELECT COUNT(*) FROM worker_execution_registration WHERE event_id = ?", eventId, 1);
        awaitCount("SELECT COUNT(*) FROM worker_execution_work_item WHERE task_id = ?", taskId, 1);
        awaitCount("SELECT COUNT(*) FROM worker_execution_result WHERE task_id = ?", taskId, 1);
        awaitCount("SELECT COUNT(*) FROM worker_event_outbox WHERE task_id = ? AND delivery_status = 'SENT'",
                taskId, 1);
        awaitWorkReported(taskId);

        var row = jdbc.queryForMap("""
                SELECT w.work_status, w.claim_generation, w.result_event_id AS work_result_event_id,
                       r.event_id AS result_event_id, r.outcome,
                       r.claim_generation AS result_generation, r.runner_id,
                       o.event_id AS outbox_event_id, o.delivery_status,
                       o.broker_partition, o.broker_offset
                FROM worker_execution_work_item w
                JOIN worker_execution_result r
                  ON r.task_id = w.task_id AND r.attempt_id = w.attempt_id
                JOIN worker_event_outbox o ON o.event_id = r.event_id
                WHERE w.task_id = ?
                """, taskId);
        assertThat(row.get("work_status")).isEqualTo("RESULT_REPORTED");
        assertThat(((Number) row.get("claim_generation")).longValue()).isEqualTo(1L);
        assertThat(row.get("work_result_event_id")).isEqualTo(row.get("result_event_id"));
        assertThat(row.get("result_event_id")).isEqualTo(row.get("outbox_event_id"));
        assertThat(row.get("outcome")).isEqualTo("SUCCEEDED");
        assertThat(((Number) row.get("result_generation")).longValue()).isEqualTo(1L);
        assertThat(row.get("runner_id").toString()).startsWith("worker-runtime-");
        assertThat(row.get("delivery_status")).isEqualTo("SENT");
        assertThat(row.get("broker_partition")).isNotNull();
        assertThat(row.get("broker_offset")).isNotNull();

        JsonNode published = awaitPublishedResult(
                ((Number) row.get("broker_partition")).intValue(),
                ((Number) row.get("broker_offset")).longValue());
        assertThat(published.path("eventType").asText()).isEqualTo("task.execution.succeeded");
        assertThat(published.path("eventId").asText()).isEqualTo(row.get("result_event_id"));
        assertThat(published.path("payload").path("taskId").asText()).isEqualTo(taskId);
        assertThat(published.path("payload").path("attemptId").asText()).isEqualTo(attemptId);

        String manifestRef = published.path("payload").path("outputManifestRef").asText();
        assertThat(manifestRef).startsWith("localmanifest://");
        Path manifestPath = OUTPUT_ROOT.resolve(
                manifestRef.substring("localmanifest://".length())).normalize();
        assertThat(manifestPath.startsWith(OUTPUT_ROOT)).isTrue();
        JsonNode manifest = objectMapper.readTree(Files.readAllBytes(manifestPath));
        String objectLocator = manifest.path("members").get(0).path("physicalLocator").asText();
        assertThat(objectLocator).startsWith("localobject://");
        Path outputPath = OUTPUT_ROOT.resolve(
                objectLocator.substring("localobject://".length())).normalize();
        assertThat(outputPath.startsWith(OUTPUT_ROOT)).isTrue();
        JsonNode output = objectMapper.readTree(Files.readAllBytes(outputPath));
        assertThat(output.path("rows")).hasSize(1);
        assertThat(output.path("rows").get(0).path("order_id").asText())
                .isEqualTo("ORDER-E2E-" + suffix);

        var duplicate = new ProducerRecord<String, byte[]>(REQUEST_TOPIC, taskId, raw);
        addHeaders(duplicate.headers(), eventId, correlationId);
        var duplicateMetadata = kafkaTemplate.send(duplicate).get(10, TimeUnit.SECONDS).getRecordMetadata();
        awaitIngressCommitted(duplicateMetadata);
        assertThat(count("SELECT COUNT(*) FROM worker_execution_request_inbox WHERE event_id = ?", eventId))
                .isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM worker_execution_work_item WHERE task_id = ?", taskId))
                .isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM worker_execution_result WHERE task_id = ?", taskId))
                .isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM worker_event_outbox WHERE task_id = ?", taskId))
                .isEqualTo(1);
    }

    private void awaitWorkReported(String id) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        while (System.nanoTime() < deadline) {
            Integer count = jdbc.queryForObject("""
                    SELECT COUNT(*) FROM worker_execution_work_item
                    WHERE task_id = ? AND work_status = 'RESULT_REPORTED'
                    """, Integer.class, id);
            if (count != null && count == 1) return;
            Thread.sleep(50L);
        }
        assertThat(jdbc.queryForObject(
                "SELECT work_status FROM worker_execution_work_item WHERE task_id = ?", String.class, id))
                .isEqualTo("RESULT_REPORTED");
    }

    private void awaitCount(String sql, Object value, int expected) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        while (System.nanoTime() < deadline) {
            Integer count = jdbc.queryForObject(sql, Integer.class, value);
            if (count != null && count == expected) return;
            Thread.sleep(50L);
        }
        assertThat(jdbc.queryForObject(sql, Integer.class, value)).isEqualTo(expected);
    }

    private int count(String sql, Object value) {
        return jdbc.queryForObject(sql, Integer.class, value);
    }

    /**
     * 按 Outbox 已确认的分区和位点读取本次成功事件。
     * 结果主题是共享的，earliest 上存在无法解析的历史记录；从主题开头扫描会在读到本次记录之前失败。
     */
    private JsonNode awaitPublishedResult(int partition, long offset) throws Exception {
        Properties properties = new Properties();
        properties.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrapServers);
        properties.put(ConsumerConfig.GROUP_ID_CONFIG, "worker-runtime-e2e-" + UUID.randomUUID());
        properties.put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, "false");
        TopicPartition topicPartition = new TopicPartition(RESULT_TOPIC, partition);
        try (KafkaConsumer<String, byte[]> consumer = new KafkaConsumer<>(
                properties, new StringDeserializer(), new ByteArrayDeserializer())) {
            consumer.assign(List.of(topicPartition));
            consumer.seek(topicPartition, offset);
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
            while (System.nanoTime() < deadline) {
                for (var message : consumer.poll(Duration.ofMillis(250))) {
                    if (message.partition() != partition || message.offset() != offset) {
                        throw new AssertionError("Kafka record partition " + message.partition()
                                + " offset " + message.offset()
                                + " does not match Outbox partition " + partition
                                + " offset " + offset);
                    }
                    return objectMapper.readTree(message.value());
                }
            }
        }
        throw new AssertionError("Published result event was not readable from Kafka at partition "
                + partition + " offset " + offset);
    }

    private void awaitIngressCommitted(org.apache.kafka.clients.producer.RecordMetadata metadata)
            throws Exception {
        TopicPartition partition = new TopicPartition(metadata.topic(), metadata.partition());
        Properties properties = new Properties();
        properties.put(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrapServers);
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
        try (AdminClient admin = AdminClient.create(properties)) {
            while (System.nanoTime() < deadline) {
                var offsets = admin.listConsumerGroupOffsets(INGRESS_GROUP)
                        .partitionsToOffsetAndMetadata().get(5, TimeUnit.SECONDS);
                var committed = offsets.get(partition);
                if (committed != null && committed.offset() > metadata.offset()) return;
                Thread.sleep(50L);
            }
        }
        throw new AssertionError("Duplicate request offset was not committed by Worker Runtime");
    }

    private static void addHeaders(Headers headers, String id, String correlation) {
        headers.add(new RecordHeader("eventId", id.getBytes(StandardCharsets.UTF_8)));
        headers.add(new RecordHeader("eventType", "task.execution.requested".getBytes(StandardCharsets.UTF_8)));
        headers.add(new RecordHeader("schemaVersion", "1".getBytes(StandardCharsets.UTF_8)));
        headers.add(new RecordHeader("correlationId", correlation.getBytes(StandardCharsets.UTF_8)));
        headers.add(new RecordHeader("content-type",
                "application/json; charset=utf-8".getBytes(StandardCharsets.UTF_8)));
    }
}
