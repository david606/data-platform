package com.mtx.dataplatform.taskcontrol.execution;

import com.mtx.dataplatform.contracts.TaskExecutionRequestedPayload;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.header.Header;
import org.apache.kafka.common.serialization.ByteArrayDeserializer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Sends a persisted outbox record through the real Kafka broker and verifies its wire identity.
 * The Compose topic-init service must provision the declared topic before this test suite runs.
 */
@ActiveProfiles("test")
@SpringBootTest
class ExecutionRequestOutboxKafkaIntegrationTest {
    private static final String TOPIC = "dp.task.execution-requested.v1";

    @Autowired private TaskExecutionService taskExecutionService;
    @Autowired private ExecutionRequestOutboxStore outboxStore;
    @Autowired private KafkaTemplate<String, byte[]> kafkaTemplate;
    @Autowired private JdbcTemplate jdbcTemplate;
    @Value("${spring.kafka.bootstrap-servers}") private String bootstrapServers;
    private final List<String> taskIds = new ArrayList<>();

    @AfterEach
    void cleanFixtures() {
        for (String taskId : taskIds) {
            jdbcTemplate.update("DELETE FROM task_execution_request_outbox WHERE task_id = ?", taskId);
            jdbcTemplate.update("DELETE FROM task_execution_context_snapshot WHERE task_id = ?", taskId);
            jdbcTemplate.update("DELETE FROM task_execution_result_report WHERE task_id = ?", taskId);
            jdbcTemplate.update("DELETE FROM task_accepted_execution_result WHERE task_id = ?", taskId);
            jdbcTemplate.update("DELETE FROM task_attempt WHERE task_id = ?", taskId);
            jdbcTemplate.update("DELETE FROM task_instance WHERE task_id = ?", taskId);
        }
    }

    @Test
    void shouldPublishPersistedRequestWithStableKeyAndRequiredHeaders() throws Exception {
        String correlationId = "outbox-kafka-" + UUID.randomUUID();
        var assignment = taskExecutionService.createTask(new TaskExecutionService.TaskCreationCommand(
                "PIPELINE_EXECUTION", "outbox-kafka-test", "v1",
                List.of(new TaskExecutionRequestedPayload.ImmutableReference("input/kafka-test", "v1")),
                List.of(), correlationId));
        taskIds.add(assignment.taskId());

        try (var consumer = new KafkaConsumer<String, byte[]>(consumerProperties())) {
            consumer.subscribe(List.of(TOPIC));
            long assignmentDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (consumer.assignment().isEmpty() && System.nanoTime() < assignmentDeadline) {
                consumer.poll(Duration.ofMillis(200));
            }
            assertThat(consumer.assignment()).isNotEmpty();

            var publisher = new ExecutionRequestOutboxPublisher(outboxStore, kafkaTemplate, true,
                    Duration.ofSeconds(30), Duration.ofSeconds(10), 1);
            publisher.publishPending();

            boolean found = false;
            long messageDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
            while (!found && System.nanoTime() < messageDeadline) {
                var records = consumer.poll(Duration.ofMillis(250));
                for (var record : records) {
                    if (!assignment.taskId().equals(record.key())) continue;
                    String eventId = header(record.headers().lastHeader("eventId"));
                    if (!assignment.eventId().equals(eventId)) continue;

                    assertThat(header(record.headers().lastHeader("eventType")))
                            .isEqualTo("task.execution.requested");
                    assertThat(header(record.headers().lastHeader("schemaVersion"))).isEqualTo("1");
                    assertThat(header(record.headers().lastHeader("correlationId"))).isEqualTo(correlationId);
                    assertThat(header(record.headers().lastHeader("content-type")))
                            .isEqualTo("application/json; charset=utf-8");
                    assertThat(new String(record.value(), StandardCharsets.UTF_8))
                            .contains("\"taskId\":\"" + assignment.taskId() + "\"")
                            .contains("\"attemptId\":\"" + assignment.attemptId() + "\"");
                    assertThat(jdbcTemplate.queryForObject("""
                            SELECT delivery_status FROM task_execution_request_outbox WHERE event_id = ?
                            """, String.class, assignment.eventId())).isEqualTo("PUBLISHED");
                    assertThat(jdbcTemplate.queryForObject("""
                            SELECT broker_partition FROM task_execution_request_outbox WHERE event_id = ?
                            """, Integer.class, assignment.eventId())).isEqualTo(record.partition());
                    assertThat(jdbcTemplate.queryForObject("""
                            SELECT broker_offset FROM task_execution_request_outbox WHERE event_id = ?
                            """, Long.class, assignment.eventId())).isEqualTo(record.offset());
                    found = true;
                    break;
                }
            }
            assertThat(found).as("execution request should arrive from the real Kafka broker").isTrue();
        }
    }

    private Properties consumerProperties() {
        Properties properties = new Properties();
        properties.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrapServers);
        properties.put(ConsumerConfig.GROUP_ID_CONFIG, "task-control-outbox-it-" + UUID.randomUUID());
        properties.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName());
        properties.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, ByteArrayDeserializer.class.getName());
        properties.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        properties.put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, "false");
        properties.put(ConsumerConfig.ISOLATION_LEVEL_CONFIG, "read_committed");
        return properties;
    }

    private static String header(Header header) {
        assertThat(header).isNotNull();
        return new String(header.value(), StandardCharsets.UTF_8);
    }
}
