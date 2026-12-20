package com.mtx.dataplatform.taskcontrol.execution;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.EventPayloadSchemaRegistry;
import com.mtx.dataplatform.contracts.TaskExecutionRequestedPayload;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.springframework.kafka.support.SendResult;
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
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeoutException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.verifyNoInteractions;

/**
 * Sends a persisted outbox record through the real Kafka broker and verifies its wire identity.
 * The Compose topic-init service must provision the declared topic before this test suite runs.
 */
@ActiveProfiles("test")
@SpringBootTest(properties = "task-control.outbox.publisher.enabled=false")
class ExecutionRequestOutboxKafkaIntegrationTest {
    private static final String TOPIC = "dp.task.execution-requested.v1";

    @Autowired private TaskExecutionService taskExecutionService;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private EventPayloadSchemaRegistry schemaRegistry;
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

            var publisher = ExecutionRequestOutboxPublisher.withDefaultTopic(outboxStore, kafkaTemplate, schemaRegistry, true,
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

                    JsonNode envelope = objectMapper.readTree(record.value());
                    assertHeaderMatchesEnvelope(record, "eventId", envelope, "eventId");
                    assertHeaderMatchesEnvelope(record, "eventType", envelope, "eventType");
                    assertHeaderMatchesEnvelope(record, "schemaVersion", envelope, "schemaVersion");
                    assertHeaderMatchesEnvelope(record, "correlationId", envelope, "correlationId");
                    assertThat(header(record.headers().lastHeader("content-type")))
                            .isEqualTo("application/json; charset=utf-8");
                    assertThat(headerCount(record, "content-type")).isEqualTo(1);
                    assertThat(envelope.path("eventId").asText()).isEqualTo(assignment.eventId());
                    assertThat(envelope.path("eventType").asText()).isEqualTo("task.execution.requested");
                    assertThat(envelope.path("schemaVersion").asInt()).isEqualTo(1);
                    assertThat(envelope.path("producer").asText()).isEqualTo("task-control");
                    assertThat(envelope.path("subject").asText()).isEqualTo("task/" + assignment.taskId());
                    assertThat(envelope.path("correlationId").asText()).isEqualTo(correlationId);
                    assertThat(envelope.path("occurredAt").isTextual()).isTrue();
                    assertThat(envelope.path("createdAt").isTextual()).isTrue();
                    assertThat(envelope.path("payload").path("taskId").asText()).isEqualTo(assignment.taskId());
                    assertThat(envelope.path("payload").path("attemptId").asText()).isEqualTo(assignment.attemptId());
                    assertThat(record.key()).isEqualTo(assignment.taskId());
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


    @Test
    void shouldRepublishSameEventWhenBrokerAcceptedButAcknowledgementWasNotObserved() throws Exception {
        String correlationId = "outbox-ack-uncertain-" + UUID.randomUUID();
        var assignment = taskExecutionService.createTask(new TaskExecutionService.TaskCreationCommand(
                "PIPELINE_EXECUTION", "outbox-ack-uncertain-test", "v1",
                List.of(new TaskExecutionRequestedPayload.ImmutableReference("input/ack-uncertain", "v1")),
                List.of(), correlationId));
        taskIds.add(assignment.taskId());

        try (var consumer = new KafkaConsumer<String, byte[]>(consumerProperties())) {
            consumer.subscribe(List.of(TOPIC));
            long assignmentDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (consumer.assignment().isEmpty() && System.nanoTime() < assignmentDeadline) {
                consumer.poll(Duration.ofMillis(200));
            }
            assertThat(consumer.assignment()).isNotEmpty();

            // The delegate waits for the real broker append to be acknowledged, then the
            // injected adapter hides that acknowledgement from the publisher. This models
            // the ambiguous outcome where Kafka has the record but the publisher must retry.
            @SuppressWarnings("unchecked")
            KafkaTemplate<String, byte[]> acknowledgementLostKafka = mock(KafkaTemplate.class);
            when(acknowledgementLostKafka.send(any(ProducerRecord.class))).thenAnswer(invocation -> {
                ProducerRecord<String, byte[]> record = invocation.getArgument(0);
                kafkaTemplate.send(record).get(10, TimeUnit.SECONDS);
                CompletableFuture<SendResult<String, byte[]>> lostAcknowledgement = new CompletableFuture<>();
                lostAcknowledgement.completeExceptionally(
                        new TimeoutException("simulated acknowledgement loss after broker append"));
                return lostAcknowledgement;
            });

            var firstPublisher = ExecutionRequestOutboxPublisher.withDefaultTopic(outboxStore, acknowledgementLostKafka, schemaRegistry, true,
                    Duration.ofSeconds(30), Duration.ofSeconds(10), 1);
            firstPublisher.publishPending();

            assertThat(jdbcTemplate.queryForObject("""
                    SELECT delivery_status FROM task_execution_request_outbox WHERE event_id = ?
                    """, String.class, assignment.eventId())).isEqualTo("PENDING");
            assertThat(jdbcTemplate.queryForObject("""
                    SELECT attempt_count FROM task_execution_request_outbox WHERE event_id = ?
                    """, Integer.class, assignment.eventId())).isEqualTo(1);
            assertThat(jdbcTemplate.queryForObject("""
                    SELECT last_error_code FROM task_execution_request_outbox WHERE event_id = ?
                    """, String.class, assignment.eventId())).isEqualTo("TIMEOUTEXCEPTION");

            var firstRecord = pollEvent(consumer, assignment.eventId());

            // Make the durable retry immediately eligible; production backoff remains unchanged.
            jdbcTemplate.update("""
                    UPDATE task_execution_request_outbox
                    SET next_attempt_at = UTC_TIMESTAMP(6)
                    WHERE event_id = ?
                    """, assignment.eventId());

            var retryPublisher = ExecutionRequestOutboxPublisher.withDefaultTopic(outboxStore, kafkaTemplate, schemaRegistry, true,
                    Duration.ofSeconds(30), Duration.ofSeconds(10), 1);
            retryPublisher.publishPending();

            assertThat(jdbcTemplate.queryForObject("""
                    SELECT delivery_status FROM task_execution_request_outbox WHERE event_id = ?
                    """, String.class, assignment.eventId())).isEqualTo("PUBLISHED");
            var secondRecord = pollEvent(consumer, assignment.eventId());

            assertThat(firstRecord.key()).isEqualTo(assignment.taskId());
            assertThat(secondRecord.key()).isEqualTo(assignment.taskId());
            assertThat(firstRecord.partition()).isEqualTo(secondRecord.partition());
            assertThat(firstRecord.offset()).isNotEqualTo(secondRecord.offset());
            assertThat(header(firstRecord.headers().lastHeader("eventId"))).isEqualTo(assignment.eventId());
            assertThat(header(secondRecord.headers().lastHeader("eventId"))).isEqualTo(assignment.eventId());
            assertThat(new String(firstRecord.value(), StandardCharsets.UTF_8))
                    .isEqualTo(new String(secondRecord.value(), StandardCharsets.UTF_8));
            assertThat(jdbcTemplate.queryForObject("""
                    SELECT broker_offset FROM task_execution_request_outbox WHERE event_id = ?
                    """, Long.class, assignment.eventId())).isEqualTo(secondRecord.offset());
        }
    }

    @Test
    void shouldQuarantinePayloadSchemaViolationWithoutSendingToKafka() throws Exception {
        var assignment = createTask("outbox-invalid-payload");
        String json = jdbcTemplate.queryForObject(
                "SELECT event_payload FROM task_execution_request_outbox WHERE event_id = ?",
                String.class, assignment.eventId());
        ObjectNode envelope = (ObjectNode) objectMapper.readTree(json);
        ((ObjectNode) envelope.path("payload")).put("unexpectedField", true);
        String invalidEnvelope = objectMapper.writeValueAsString(envelope);
        jdbcTemplate.update("UPDATE task_execution_request_outbox SET event_payload = ? WHERE event_id = ?",
                invalidEnvelope, assignment.eventId());

        // Prove the exact persisted envelope is rejected before exercising the publisher branch.
        assertThatThrownBy(() -> schemaRegistry.validate(invalidEnvelope))
                .isInstanceOf(EventPayloadSchemaRegistry.ContractValidationException.class)
                .hasMessage("EVENT_PAYLOAD_SCHEMA_INVALID");

        @SuppressWarnings("unchecked")
        KafkaTemplate<String, byte[]> kafkaMock = mock(KafkaTemplate.class);
        var publisher = ExecutionRequestOutboxPublisher.withDefaultTopic(outboxStore, kafkaMock, schemaRegistry, true,
                Duration.ofSeconds(30), Duration.ofSeconds(10), 1);
        publisher.publishPending();

        var outboxState = jdbcTemplate.queryForMap("""
                SELECT delivery_status, claim_token, lease_until, attempt_count, last_error_code
                FROM task_execution_request_outbox WHERE event_id = ?
                """, assignment.eventId());
        assertThat(outboxState.get("delivery_status"))
                .as("Outbox state after deterministic schema rejection; claim metadata: %s", outboxState)
                .isEqualTo("QUARANTINED");
        assertThat(outboxState.get("last_error_code")).isEqualTo("EVENT_PAYLOAD_SCHEMA_INVALID");
        assertThat(outboxState.get("claim_token")).isNull();
        assertThat(outboxState.get("lease_until")).isNull();
        verifyNoInteractions(kafkaMock);
    }

    @Test
    void shouldQuarantineUnknownSchemaVersionWithoutSendingToKafka() throws Exception {
        var assignment = createTask("outbox-unknown-schema");
        String json = jdbcTemplate.queryForObject(
                "SELECT event_payload FROM task_execution_request_outbox WHERE event_id = ?",
                String.class, assignment.eventId());
        ObjectNode envelope = (ObjectNode) objectMapper.readTree(json);
        envelope.put("schemaVersion", 2);
        jdbcTemplate.update("UPDATE task_execution_request_outbox SET event_payload = ? WHERE event_id = ?",
                objectMapper.writeValueAsString(envelope), assignment.eventId());

        @SuppressWarnings("unchecked")
        KafkaTemplate<String, byte[]> kafkaMock = mock(KafkaTemplate.class);
        var publisher = ExecutionRequestOutboxPublisher.withDefaultTopic(outboxStore, kafkaMock, schemaRegistry, true,
                Duration.ofSeconds(30), Duration.ofSeconds(10), 1);
        publisher.publishPending();

        assertThat(jdbcTemplate.queryForObject(
                "SELECT delivery_status FROM task_execution_request_outbox WHERE event_id = ?",
                String.class, assignment.eventId())).isEqualTo("QUARANTINED");
        assertThat(jdbcTemplate.queryForObject(
                "SELECT last_error_code FROM task_execution_request_outbox WHERE event_id = ?",
                String.class, assignment.eventId())).isEqualTo("EVENT_SCHEMA_NOT_FOUND");
        verifyNoInteractions(kafkaMock);
    }

    private TaskExecutionService.TaskAssignment createTask(String prefix) {
        var assignment = taskExecutionService.createTask(new TaskExecutionService.TaskCreationCommand(
                "PIPELINE_EXECUTION", prefix, "v1",
                List.of(new TaskExecutionRequestedPayload.ImmutableReference("input/" + prefix, "v1")),
                List.of(), prefix + "-" + UUID.randomUUID()));
        taskIds.add(assignment.taskId());
        return assignment;
    }

    private static ConsumerRecord<String, byte[]> pollEvent(
            KafkaConsumer<String, byte[]> consumer, String eventId) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
        while (System.nanoTime() < deadline) {
            for (var record : consumer.poll(Duration.ofMillis(250))) {
                var header = record.headers().lastHeader("eventId");
                if (header != null && eventId.equals(new String(header.value(), StandardCharsets.UTF_8))) {
                    return record;
                }
            }
        }
        throw new AssertionError("Timed out waiting for Kafka event " + eventId);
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

    private static void assertHeaderMatchesEnvelope(
            ConsumerRecord<String, byte[]> record, String headerName, JsonNode envelope, String fieldName) {
        assertThat(headerCount(record, headerName)).as(headerName + " must appear exactly once").isEqualTo(1);
        Header header = record.headers().lastHeader(headerName);
        assertThat(header).isNotNull();
        assertThat(header.value()).containsExactly(envelope.path(fieldName).asText().getBytes(StandardCharsets.UTF_8));
    }

    private static int headerCount(ConsumerRecord<String, byte[]> record, String name) {
        int count = 0;
        for (Header ignored : record.headers().headers(name)) count++;
        return count;
    }

    private static String header(Header header) {
        assertThat(header).isNotNull();
        return new String(header.value(), StandardCharsets.UTF_8);
    }
}
