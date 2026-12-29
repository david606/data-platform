package com.mtx.dataplatform.workerruntime.executionrequest;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.PlatformEventEnvelope;
import com.mtx.dataplatform.contracts.TaskExecutionRequestedPayload;
import com.mtx.dataplatform.workerruntime.Application;
import org.apache.kafka.clients.admin.AdminClient;
import org.apache.kafka.clients.admin.AdminClientConfig;
import org.apache.kafka.clients.admin.ConsumerGroupDescription;
import org.apache.kafka.clients.consumer.OffsetAndMetadata;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.header.Headers;
import org.apache.kafka.common.header.internals.RecordHeader;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.config.KafkaListenerEndpointRegistry;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 验证在真实 JVM 进程终止并重启之后，请求入口能够恢复。
 * 父测试上下文会暂停自己的监听器，同时另一个独立的 Worker Runtime JVM 接管同一个
 * 消费组、MySQL 测试 Schema 与 Kafka broker。
 */
@ActiveProfiles("test")
@SpringBootTest(properties = {
        "spring.kafka.listener.auto-startup=true",
        "spring.kafka.listener.concurrency=1",
        "worker-runtime.kafka.consumer.execution-requested-topic=dp.task.execution-requested.it.v1",
        "worker-runtime.kafka.consumer.execution-requested-group=worker-runtime.task-execution-requested-restart"
})
class TaskExecutionRequestedProcessRestartIntegrationTest {
    private static final String TOPIC = "dp.task.execution-requested.it.v1";
    private static final String GROUP = "worker-runtime.task-execution-requested-restart";
    private static final String LISTENER_ID = "worker-runtime-task-execution-requested-listener";

    @Autowired private KafkaTemplate<String, byte[]> kafkaTemplate;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private KafkaListenerEndpointRegistry listenerRegistry;
    @Value("${spring.kafka.bootstrap-servers}") private String bootstrapServers;

    @DynamicPropertySource
    static void ingestionEndpoint(DynamicPropertyRegistry registry) {
        registry.add("worker-runtime.input.ingestion.base-url", TestIngestionRawPayloadServer::start);
        // 父测试上下文只负责发消息与断言；真实 Runner 只在子 JVM 中按 enableRunner 开启。
        registry.add("worker-runtime.runner.enabled", () -> "false");
    }

    @AfterAll
    static void stopIngestionEndpoint() {
        TestIngestionRawPayloadServer.stop();
    }

    @Test
    void shouldRecoverCommittedRegistrationAfterWorkerRuntimeJvmRestart() throws Exception {
        String suffix = UUID.randomUUID().toString().replace("-", "");
        String eventId = UUID.randomUUID().toString();
        String taskId = "process-restart-" + suffix;
        String attemptId = "attempt-" + suffix;
        String correlationId = "process-restart-" + suffix;
        var input = TestIngestionRawPayloadServer.register(
                "{\"order_id\":\"ORDER-RESTART-" + suffix + "\"}");
        var payload = new TaskExecutionRequestedPayload(
                taskId, attemptId, 1L, "PIPELINE_EXECUTION",
                "pipeline-process-restart", "v1",
                List.of(new TaskExecutionRequestedPayload.ImmutableReference(input.ref(), input.digest())),
                List.of());
        var envelope = new PlatformEventEnvelope<>(
                eventId, "task.execution.requested", 1,
                Instant.now(), Instant.now(), "task-control", "task/" + taskId,
                correlationId, null, payload);
        byte[] rawMessage = objectMapper.writeValueAsBytes(envelope);

        var parentContainer = listenerRegistry.getListenerContainer(LISTENER_ID);
        assertThat(parentContainer).as("parent test listener").isNotNull();
        parentContainer.stop();

        Path firstLog = Files.createTempFile("worker-runtime-first-process-", ".log");
        Path secondLog = Files.createTempFile("worker-runtime-second-process-", ".log");
        Process first = null;
        Process second = null;
        try {
            first = startWorkerProcess(firstLog, false);
            awaitProcessStarted(first, firstLog);

            var record = new ProducerRecord<String, byte[]>(TOPIC, taskId, rawMessage);
            addHeaders(record.headers(), eventId, correlationId);
            var metadata = kafkaTemplate.send(record).get(10, TimeUnit.SECONDS).getRecordMetadata();

            awaitCount("SELECT COUNT(*) FROM worker_execution_request_inbox WHERE event_id = ?", eventId, 1);
            awaitCount("SELECT COUNT(*) FROM worker_execution_registration WHERE event_id = ?", eventId, 1);
            awaitCount("SELECT COUNT(*) FROM worker_execution_work_item WHERE task_id = ? AND attempt_id = ?",
                    taskId, attemptId, 1);
            awaitCommitted(metadata, metadata.offset() + 1);
            long committedBeforeRestart = committedOffset(metadata);
            assertThat(committedBeforeRestart).isGreaterThanOrEqualTo(metadata.offset() + 1);

            stopWorkerProcess(first);
            first = null;

            second = startWorkerProcess(secondLog, true);
            awaitProcessStarted(second, secondLog);
            awaitConsumerGroupStable();

            // 给重启后的消费者留出时间，以完成分区分配并执行任何立即可用的 poll。
            Thread.sleep(1_500L);
            assertThat(second.isAlive()).as("restarted Worker Runtime process").isTrue();
            assertThat(count("SELECT COUNT(*) FROM worker_execution_request_inbox WHERE event_id = ?", eventId))
                    .isEqualTo(1);
            assertThat(count("SELECT COUNT(*) FROM worker_execution_registration WHERE event_id = ?", eventId))
                    .isEqualTo(1);
            awaitCount("""
                    SELECT COUNT(*) FROM worker_execution_work_item
                    WHERE task_id = ? AND attempt_id = ? AND work_status = 'RESULT_REPORTED'
                    """, taskId, attemptId, 1);
            awaitCount("""
                    SELECT COUNT(*) FROM worker_event_outbox
                    WHERE task_id = ? AND delivery_status = 'SENT'
                    """, taskId, 1);
            assertThat(count("SELECT COUNT(*) FROM worker_execution_result WHERE task_id = ?", taskId))
                    .isEqualTo(1);
            assertThat(committedOffset(metadata)).isEqualTo(committedBeforeRestart);
        } finally {
            if (second != null) stopWorkerProcess(second);
            if (first != null) stopWorkerProcess(first);
            parentContainer.start();
            Files.deleteIfExists(firstLog);
            Files.deleteIfExists(secondLog);
            jdbcTemplate.update("DELETE FROM worker_execution_work_item WHERE task_id = ?", taskId);
            jdbcTemplate.update("DELETE FROM worker_execution_result WHERE task_id = ?", taskId);
            jdbcTemplate.update("DELETE FROM worker_event_outbox WHERE task_id = ?", taskId);
            jdbcTemplate.update("DELETE FROM worker_execution_registration WHERE task_id = ?", taskId);
            jdbcTemplate.update("DELETE FROM worker_execution_request_inbox WHERE event_id = ?", eventId);
        }
    }

    private Process startWorkerProcess(Path logFile, boolean enableRunner) throws Exception {
        String classpath = System.getProperty("surefire.test.class.path",
                System.getProperty("java.class.path"));
        ProcessBuilder builder = new ProcessBuilder(
                Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-cp", classpath,
                Application.class.getName(),
                "--spring.profiles.active=test",
                "--spring.kafka.listener.auto-startup=true",
                "--spring.kafka.listener.concurrency=1",
                "--worker-runtime.kafka.consumer.execution-requested-topic=dp.task.execution-requested.it.v1",
                "--worker-runtime.kafka.consumer.execution-requested-group=worker-runtime.task-execution-requested-restart",
                "--worker-runtime.outbox.publisher.enabled=" + enableRunner,
                "--worker-runtime.outbox.publisher.poll-delay=50",
                "--worker-runtime.outbox.publisher.lease-duration=10s",
                "--worker-runtime.outbox.publisher.send-timeout=5s",
                "--worker-runtime.runner.enabled=" + enableRunner,
                "--worker-runtime.runner.poll-delay=50ms",
                "--worker-runtime.runner.max-concurrency=1",
                "--worker-runtime.runner.lease-duration=10s",
                "--worker-runtime.runner.heartbeat-interval=2s",
                "--worker-runtime.runner.shutdown-timeout=10s",
                // 子进程不得继承父 Shell 的 Runner 目标过滤，否则会领取不到本测试的任务。
                // 显式传入空值，覆盖任何继承来的环境变量。
                "--worker-runtime.runner.target-task-id=",
                "--worker-runtime.runner.target-attempt-id=",
                "--worker-runtime.runner.max-claims=",
                "--worker-runtime.executor.mock.enabled=true",
                "--worker-runtime.executor.mock.mode=SUCCEEDED",
                "--worker-runtime.input.ingestion.base-url=" + TestIngestionRawPayloadServer.start(),
                "--worker-runtime.input.ingestion.service-token=worker-it-ingestion-token",
                "--server.port=0");
        // 命令行参数优先级高于环境变量，但这里再显式清理一次，
        // 避免将来某个配置项改从环境变量读取时又被开发者 Shell 影响。
        Map<String, String> childEnvironment = builder.environment();
        childEnvironment.remove("WORKER_RUNTIME_RUNNER_ENABLED");
        childEnvironment.remove("WORKER_RUNTIME_RUNNER_TARGET_TASK_ID");
        childEnvironment.remove("WORKER_RUNTIME_RUNNER_TARGET_ATTEMPT_ID");
        childEnvironment.remove("WORKER_RUNTIME_RUNNER_MAX_CLAIMS");
        childEnvironment.remove("WORKER_RUNTIME_MOCK_EXECUTOR_ENABLED");
        childEnvironment.remove("WORKER_RUNTIME_MOCK_EXECUTOR_MODE");
        childEnvironment.remove("WORKER_RUNTIME_MOCK_EXECUTOR_OUTPUT");
        builder.redirectErrorStream(true);
        builder.redirectOutput(logFile.toFile());
        builder.environment().put("NACOS_DISCOVERY_ENABLED", "false");
        builder.environment().put("WORKER_RUNTIME_KAFKA_LISTENER_CONCURRENCY", "1");
        builder.environment().put("WORKER_OUTBOX_PUBLISHER_ENABLED", Boolean.toString(enableRunner));
        return builder.start();
    }

    private static void awaitProcessStarted(Process process, Path logFile) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
        while (System.nanoTime() < deadline) {
            if (!process.isAlive()) {
                throw new AssertionError("Worker Runtime process exited during startup:\n" + Files.readString(logFile));
            }
            String log = Files.readString(logFile);
            if (log.contains("Started Application")) return;
            Thread.sleep(100L);
        }
        throw new AssertionError("Worker Runtime process did not start within 60 seconds:\n" + Files.readString(logFile));
    }

    private static void stopWorkerProcess(Process process) throws Exception {
        process.destroy();
        if (!process.waitFor(15, TimeUnit.SECONDS)) {
            process.destroyForcibly();
            assertThat(process.waitFor(10, TimeUnit.SECONDS)).as("Worker Runtime process termination").isTrue();
        }
    }

    private void awaitConsumerGroupStable() throws Exception {
        Properties properties = new Properties();
        properties.put(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrapServers);
        try (var admin = AdminClient.create(properties)) {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
            while (System.nanoTime() < deadline) {
                Map<String, ConsumerGroupDescription> groups =
                        admin.describeConsumerGroups(List.of(GROUP)).all().get(5, TimeUnit.SECONDS);
                ConsumerGroupDescription group = groups.get(GROUP);
                if (group != null && "STABLE".equalsIgnoreCase(group.state().toString())
                        && !group.members().isEmpty()) return;
                Thread.sleep(100L);
            }
        }
        throw new AssertionError("Worker Runtime consumer group did not become stable after process restart");
    }

    private long committedOffset(org.apache.kafka.clients.producer.RecordMetadata metadata) throws Exception {
        TopicPartition partition = new TopicPartition(metadata.topic(), metadata.partition());
        Properties properties = new Properties();
        properties.put(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrapServers);
        try (var admin = AdminClient.create(properties)) {
            OffsetAndMetadata committed = admin.listConsumerGroupOffsets(GROUP)
                    .partitionsToOffsetAndMetadata().get(5, TimeUnit.SECONDS).get(partition);
            return committed == null ? -1L : committed.offset();
        }
    }

    private void awaitCommitted(org.apache.kafka.clients.producer.RecordMetadata metadata,
                                long expectedOffset) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        while (System.nanoTime() < deadline) {
            if (committedOffset(metadata) >= expectedOffset) return;
            Thread.sleep(100L);
        }
        throw new AssertionError("Kafka offset was not committed before process restart");
    }

    private void awaitCount(String sql, Object value, int expected) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        while (System.nanoTime() < deadline) {
            if (count(sql, value) == expected) return;
            Thread.sleep(100L);
        }
        assertThat(count(sql, value)).isEqualTo(expected);
    }

    private void awaitCount(String sql, Object first, Object second, int expected) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        while (System.nanoTime() < deadline) {
            if (count(sql, first, second) == expected) return;
            Thread.sleep(100L);
        }
        assertThat(count(sql, first, second)).isEqualTo(expected);
    }

    private int count(String sql, Object first, Object second) {
        return jdbcTemplate.queryForObject(sql, Integer.class, first, second);
    }

    private int count(String sql, Object value) {
        return jdbcTemplate.queryForObject(sql, Integer.class, value);
    }

    private static void addHeaders(Headers headers, String eventId, String correlationId) {
        headers.add(new RecordHeader("eventId", eventId.getBytes(StandardCharsets.UTF_8)));
        headers.add(new RecordHeader("eventType", "task.execution.requested".getBytes(StandardCharsets.UTF_8)));
        headers.add(new RecordHeader("schemaVersion", "1".getBytes(StandardCharsets.UTF_8)));
        headers.add(new RecordHeader("correlationId", correlationId.getBytes(StandardCharsets.UTF_8)));
        headers.add(new RecordHeader("content-type",
                "application/json; charset=utf-8".getBytes(StandardCharsets.UTF_8)));
    }
}
