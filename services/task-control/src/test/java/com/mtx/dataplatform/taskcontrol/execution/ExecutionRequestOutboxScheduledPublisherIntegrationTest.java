package com.mtx.dataplatform.taskcontrol.execution;

import com.mtx.dataplatform.contracts.TaskExecutionRequestedPayload;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.serialization.ByteArrayDeserializer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Verifies that the Spring scheduled publisher drains a committed outbox row without
 * a direct call to publishPending(). MySQL and Kafka are the real integration services.
 */
@ActiveProfiles("test")
@SpringBootTest(properties = {
        "task-control.outbox.publisher.enabled=true",
        "task-control.outbox.publisher.poll-delay=100",
        "task-control.outbox.publisher.lease-duration=30s",
        "task-control.outbox.publisher.send-timeout=10s",
        "task-control.outbox.publisher.batch-size=5"
})
class ExecutionRequestOutboxScheduledPublisherIntegrationTest {
    private static final String TOPIC = "dp.task.execution-requested.v1";

    @Autowired private TaskExecutionService taskExecutionService;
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
    void shouldPublishCommittedOutboxAutomaticallyOnSpringSchedule() throws Exception {
        String correlationId = "outbox-scheduled-" + UUID.randomUUID();

        try (var consumer = new KafkaConsumer<String, byte[]>(consumerProperties())) {
            consumer.subscribe(List.of(TOPIC));
            long assignmentDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (consumer.assignment().isEmpty() && System.nanoTime() < assignmentDeadline) {
                consumer.poll(Duration.ofMillis(100));
            }
            assertThat(consumer.assignment()).as("Kafka consumer must be assigned before task creation")
                    .isNotEmpty();

            var assignment = taskExecutionService.createTask(new TaskExecutionService.TaskCreationCommand(
                    "PIPELINE_EXECUTION", "outbox-scheduled-publisher-test", "v1",
                    List.of(new TaskExecutionRequestedPayload.ImmutableReference("input/scheduled-test", "v1")),
                    List.of(), correlationId));
            taskIds.add(assignment.taskId());

            // Deliberately do not instantiate the publisher or call publishPending().
            // The enabled @Scheduled method must claim and publish this outbox row.
            ConsumerRecord<String, byte[]> received = awaitEvent(consumer, assignment.eventId());
            assertThat(received.key()).isEqualTo(assignment.taskId());
            assertThat(received.topic()).isEqualTo(TOPIC);
            assertThat(new String(received.value(), java.nio.charset.StandardCharsets.UTF_8))
                    .contains("\"taskId\":\"" + assignment.taskId() + "\"")
                    .contains("\"attemptId\":\"" + assignment.attemptId() + "\"");

            long publishedDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            String deliveryStatus = null;
            while (System.nanoTime() < publishedDeadline) {
                deliveryStatus = jdbcTemplate.queryForObject("""
                        SELECT delivery_status FROM task_execution_request_outbox WHERE event_id = ?
                        """, String.class, assignment.eventId());
                if ("PUBLISHED".equals(deliveryStatus)) break;
                Thread.sleep(50);
            }
            assertThat(deliveryStatus).isEqualTo("PUBLISHED");
            assertThat(jdbcTemplate.queryForObject("""
                    SELECT broker_partition FROM task_execution_request_outbox WHERE event_id = ?
                    """, Integer.class, assignment.eventId())).isEqualTo(received.partition());
            assertThat(jdbcTemplate.queryForObject("""
                    SELECT broker_offset FROM task_execution_request_outbox WHERE event_id = ?
                    """, Long.class, assignment.eventId())).isEqualTo(received.offset());
        }
    }

    private ConsumerRecord<String, byte[]> awaitEvent(KafkaConsumer<String, byte[]> consumer, String eventId) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        while (System.nanoTime() < deadline) {
            for (var record : consumer.poll(Duration.ofMillis(200))) {
                var header = record.headers().lastHeader("eventId");
                if (header != null && eventId.equals(
                        new String(header.value(), java.nio.charset.StandardCharsets.UTF_8))) {
                    return record;
                }
            }
        }
        throw new AssertionError("Timed out waiting for scheduled Kafka event " + eventId);
    }

    private Properties consumerProperties() {
        Properties properties = new Properties();
        properties.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrapServers);
        properties.put(ConsumerConfig.GROUP_ID_CONFIG, "task-control-outbox-scheduled-it-" + UUID.randomUUID());
        properties.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName());
        properties.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, ByteArrayDeserializer.class.getName());
        properties.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        properties.put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, "false");
        properties.put(ConsumerConfig.ISOLATION_LEVEL_CONFIG, "read_committed");
        return properties;
    }
}
