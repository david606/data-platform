package com.mtx.dataplatform.taskcontrol.execution;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.TaskExecutionRequestedPayload;
import org.apache.kafka.clients.admin.AdminClient;
import org.apache.kafka.clients.admin.AdminClientConfig;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.TopicPartition;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.context.ActiveProfiles;

import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Verifies the Task Control result consumer against the real Kafka broker and isolated test schema.
 * The dedicated test Topic and Group prevent the running Compose service from stealing test records.
 * Worker Runtime publishes the same envelope and payload shape through its transactional Outbox.
 */
@ActiveProfiles("test")
@SpringBootTest(properties = {
        "spring.kafka.listener.auto-startup=true",
        "task-control.kafka.listener.concurrency=1",
        "task-control.outbox.publisher.enabled=false"
})
class TaskExecutionResultKafkaConsumerIntegrationTest {

    @Value("${task-control.kafka.result-listener.succeeded-topic}") private String succeededTopic;
    @Value("${task-control.kafka.result-listener.group-id}") private String consumerGroupId;

    @Autowired private TaskExecutionService taskExecutionService;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private KafkaTemplate<String, byte[]> kafka;
    @Autowired private ObjectMapper mapper;
    @Value("${spring.kafka.bootstrap-servers}") private String bootstrapServers;

    private final List<String> taskIds = new java.util.ArrayList<>();
    private final List<String> eventIds = new java.util.ArrayList<>();

    @AfterEach
    void cleanFixtures() {
        for (String eventId : eventIds) {
            jdbc.update("DELETE FROM task_execution_dead_letter WHERE event_id = ?", eventId);
            jdbc.update("DELETE FROM task_execution_consumer_retry WHERE event_id = ?", eventId);
            jdbc.update("DELETE FROM task_execution_inbox WHERE event_id = ?", eventId);
        }
        for (String taskId : taskIds) {
            jdbc.update("DELETE FROM task_execution_result_report WHERE task_id = ?", taskId);
            jdbc.update("DELETE FROM task_accepted_execution_result WHERE task_id = ?", taskId);
            jdbc.update("DELETE FROM task_execution_request_outbox WHERE task_id = ?", taskId);
            jdbc.update("DELETE FROM task_execution_context_snapshot WHERE task_id = ?", taskId);
            jdbc.update("DELETE FROM task_attempt WHERE task_id = ?", taskId);
            jdbc.update("DELETE FROM task_instance WHERE task_id = ?", taskId);
        }
    }

    @Test
    void shouldConsumeWorkerSuccessEventCommitTaskResultAndDeduplicateKafkaRedelivery() throws Exception {
        var assignment = createTask("task-result-accepted");
        String eventId = UUID.randomUUID().toString();
        eventIds.add(eventId);
        byte[] event = successEvent(assignment, eventId);
        var first = publish(assignment.taskId(), event);

        awaitInbox(eventId, "ACCEPTED");
        awaitTaskStatus(assignment.taskId(), "SUCCEEDED");
        awaitCommitted(first);

        // A broker redelivery has a new physical offset but retains the same logical Event ID and bytes.
        var duplicate = publish(assignment.taskId(), event);
        awaitRetryRows(eventId, 2);
        awaitCommitted(duplicate);

        assertThat(count("SELECT COUNT(*) FROM task_execution_inbox WHERE event_id = ?", eventId)).isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM task_execution_result_report WHERE event_id = ?", eventId)).isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM task_accepted_execution_result WHERE task_id = ?",
                assignment.taskId())).isEqualTo(1);
        assertThat(jdbc.queryForObject(
                "SELECT disposition FROM task_execution_inbox WHERE event_id = ?", String.class, eventId))
                .isEqualTo("ACCEPTED");
        assertThat(jdbc.queryForObject(
                "SELECT processing_status FROM task_execution_consumer_retry WHERE event_id = ? ORDER BY source_offset DESC LIMIT 1",
                String.class, eventId)).isEqualTo("PROCESSED");
    }

    @Test
    void shouldRecordStaleWorkerAttemptWithoutAcceptingItAsCurrentTaskResult() throws Exception {
        var original = createTask("task-result-stale");
        var replacement = taskExecutionService.allocateNextAttempt(original.taskId());
        String eventId = UUID.randomUUID().toString();
        eventIds.add(eventId);

        var metadata = publish(original.taskId(), successEvent(original, eventId));
        awaitInbox(eventId, "STALE_ATTEMPT");
        awaitCommitted(metadata);

        assertThat(replacement.attemptId()).isNotEqualTo(original.attemptId());
        assertThat(count("SELECT COUNT(*) FROM task_accepted_execution_result WHERE task_id = ?",
                original.taskId())).isZero();
        assertThat(jdbc.queryForObject(
                "SELECT status FROM task_instance WHERE task_id = ?", String.class, original.taskId()))
                .isEqualTo("RUNNING");
        assertThat(jdbc.queryForObject(
                "SELECT current_attempt_id FROM task_instance WHERE task_id = ?", String.class, original.taskId()))
                .isEqualTo(replacement.attemptId());
        assertThat(jdbc.queryForObject(
                "SELECT disposition FROM task_execution_result_report WHERE event_id = ?", String.class, eventId))
                .isEqualTo("STALE_ATTEMPT");
    }

    private TaskExecutionService.TaskAssignment createTask(String prefix) {
        String suffix = UUID.randomUUID().toString().replace("-", "");
        var command = new TaskExecutionService.TaskCreationCommand(
                "PIPELINE_EXECUTION", prefix, "v1",
                List.of(new TaskExecutionRequestedPayload.ImmutableReference("input://" + prefix, "v1")),
                List.of(), prefix + "-" + suffix);
        var assignment = taskExecutionService.createTask(command);
        taskIds.add(assignment.taskId());
        return assignment;
    }

    private byte[] successEvent(TaskExecutionService.TaskAssignment assignment, String eventId) throws Exception {
        Instant now = Instant.now();
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("taskId", assignment.taskId());
        payload.put("attemptId", assignment.attemptId());
        payload.put("fencingToken", assignment.fencingToken());
        payload.put("outputManifestRef", "manifest://" + assignment.taskId() + "/" + assignment.attemptId());
        payload.put("resultDigest", "a".repeat(64));

        Map<String, Object> envelope = new LinkedHashMap<>();
        envelope.put("eventId", eventId);
        envelope.put("eventType", "task.execution.succeeded");
        envelope.put("schemaVersion", 1);
        envelope.put("occurredAt", now.toString());
        envelope.put("createdAt", now.toString());
        envelope.put("producer", "worker-runtime");
        envelope.put("subject", "task/" + assignment.taskId());
        envelope.put("correlationId", "result-" + assignment.taskId());
        envelope.put("payload", payload);
        return mapper.writeValueAsBytes(envelope);
    }

    private org.apache.kafka.clients.producer.RecordMetadata publish(String taskId, byte[] event)
            throws Exception {
        return kafka.send(new ProducerRecord<>(succeededTopic, taskId, event))
                .get(10, TimeUnit.SECONDS).getRecordMetadata();
    }

    private void awaitInbox(String eventId, String disposition) throws Exception {
        await(() -> count("SELECT COUNT(*) FROM task_execution_inbox WHERE event_id = ? AND disposition = ?",
                eventId, disposition) == 1, "Task Execution Inbox disposition " + disposition);
    }

    private void awaitTaskStatus(String taskId, String status) throws Exception {
        await(() -> status.equals(jdbc.queryForObject(
                "SELECT status FROM task_instance WHERE task_id = ?", String.class, taskId)),
                "Task status " + status);
    }

    private void awaitRetryRows(String eventId, int expected) throws Exception {
        await(() -> count("SELECT COUNT(*) FROM task_execution_consumer_retry WHERE event_id = ?",
                eventId) == expected, "Kafka physical retry ledger rows");
    }

    private void awaitCommitted(org.apache.kafka.clients.producer.RecordMetadata metadata) throws Exception {
        TopicPartition partition = new TopicPartition(metadata.topic(), metadata.partition());
        Properties properties = new Properties();
        properties.put(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrapServers);
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        try (AdminClient admin = AdminClient.create(properties)) {
            while (System.nanoTime() < deadline) {
                var offsets = admin.listConsumerGroupOffsets(consumerGroupId)
                        .partitionsToOffsetAndMetadata().get(5, TimeUnit.SECONDS);
                var committed = offsets.get(partition);
                if (committed != null && committed.offset() > metadata.offset()) return;
                Thread.sleep(50L);
            }
        }
        throw new AssertionError("Task Control did not commit result offset " + metadata.offset());
    }

    private void await(java.util.function.BooleanSupplier condition, String description) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        while (System.nanoTime() < deadline) {
            if (condition.getAsBoolean()) return;
            Thread.sleep(50L);
        }
        assertThat(condition.getAsBoolean()).as(description).isTrue();
    }

    private int count(String sql, Object... args) {
        Integer value = jdbc.queryForObject(sql, Integer.class, args);
        return value == null ? 0 : value;
    }
}
