package com.mtx.dataplatform.workerruntime.executionrequest;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.PlatformEventEnvelope;
import com.mtx.dataplatform.contracts.TaskExecutionRequestedPayload;
import org.apache.kafka.clients.admin.AdminClient;
import org.apache.kafka.clients.admin.AdminClientConfig;
import org.apache.kafka.clients.consumer.OffsetAndMetadata;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.header.Headers;
import org.apache.kafka.common.header.internals.RecordHeader;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.config.KafkaListenerEndpointRegistry;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.context.ActiveProfiles;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

/**
 * Verifies the Worker Runtime request ingress against the Compose Kafka broker and MySQL test schema.
 * These tests exercise the actual listener for broker-delivered records; the database-failure case
 * invokes the same listener method directly so its acknowledgment boundary can be asserted precisely.
 */
@ActiveProfiles("test")
@SpringBootTest(properties = {
        "spring.kafka.listener.auto-startup=true",
        "spring.kafka.listener.concurrency=1",
        "worker-runtime.kafka.consumer.execution-requested-topic=dp.task.execution-requested.it.v1",
        "worker-runtime.kafka.consumer.execution-requested-group=worker-runtime.task-execution-requested-it-consumer"
})
class TaskExecutionRequestedKafkaConsumerIntegrationTest {
    private static final String TOPIC = "dp.task.execution-requested.it.v1";
    private static final String GROUP = "worker-runtime.task-execution-requested-it-consumer";
    private static final String LISTENER_ID = "worker-runtime-task-execution-requested-listener";

    @Autowired private KafkaTemplate<String, byte[]> kafkaTemplate;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private TaskExecutionRequestedKafkaConsumer listener;
    @Autowired private ExecutionRequestRegistrationService registrations;
    @Autowired private KafkaListenerEndpointRegistry listenerRegistry;
    @Value("${spring.kafka.bootstrap-servers}") private String bootstrapServers;

    private final List<String> eventIds = new java.util.ArrayList<>();
    private final List<String> taskIds = new java.util.ArrayList<>();
    private final List<QuarantinePosition> quarantinePositions = new java.util.ArrayList<>();

    @AfterEach
    void cleanFixtures() {
        for (QuarantinePosition position : quarantinePositions) {
            jdbcTemplate.update("""
                    DELETE FROM worker_execution_request_quarantine
                    WHERE source_topic = ? AND source_partition = ? AND source_offset = ?
                    """, TOPIC, position.partition(), position.offset());
        }
        // Work items reference registrations; remove dependent rows before their parents.
        for (String taskId : taskIds) {
            jdbcTemplate.update("DELETE FROM worker_execution_work_item WHERE task_id = ?", taskId);
            jdbcTemplate.update("DELETE FROM worker_execution_registration WHERE task_id = ?", taskId);
        }
        for (String eventId : eventIds) {
            jdbcTemplate.update("DELETE FROM worker_execution_registration WHERE event_id = ?", eventId);
            jdbcTemplate.update("DELETE FROM worker_execution_request_inbox WHERE event_id = ?", eventId);
        }
    }

    @Test
    void shouldPersistInboxAndRegistrationBeforeCommittingKafkaOffsetAndRetainThemAcrossListenerRestart()
            throws Exception {
        var message = createMessage("worker-ingress-success");
        var metadata = send(message);

        awaitCount("SELECT COUNT(*) FROM worker_execution_request_inbox WHERE event_id = ?",
                message.eventId(), 1);
        awaitCount("SELECT COUNT(*) FROM worker_execution_registration WHERE event_id = ?",
                message.eventId(), 1);
        awaitCommitted(metadata, metadata.offset() + 1);

        var container = listenerRegistry.getListenerContainer(LISTENER_ID);
        assertThat(container).isNotNull();
        container.stop();
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM worker_execution_request_inbox WHERE event_id = ?",
                Integer.class, message.eventId())).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM worker_execution_registration WHERE event_id = ?",
                Integer.class, message.eventId())).isEqualTo(1);
        container.start();
    }

    @Test
    void shouldTreatSameEventAsDuplicateAndQuarantineSameEventIdWithDifferentPayload() throws Exception {
        var original = createMessage("worker-ingress-duplicate");
        var first = send(original);
        awaitCount("SELECT COUNT(*) FROM worker_execution_registration WHERE event_id = ?",
                original.eventId(), 1);
        awaitCommitted(first, first.offset() + 1);

        var duplicate = send(original);
        awaitCommitted(duplicate, duplicate.offset() + 1);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM worker_execution_request_inbox WHERE event_id = ?",
                Integer.class, original.eventId())).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM worker_execution_registration WHERE event_id = ?",
                Integer.class, original.eventId())).isEqualTo(1);

        var conflict = createMessageWithEventId(original.eventId(), "worker-ingress-conflict");
        var conflictMetadata = send(conflict);
        quarantinePositions.add(new QuarantinePosition(conflictMetadata.partition(), conflictMetadata.offset()));
        awaitCount("""
                SELECT COUNT(*) FROM worker_execution_request_quarantine
                WHERE source_topic = ? AND source_partition = ? AND source_offset = ?
                  AND error_code = 'EVENT_ID_PAYLOAD_CONFLICT'
                """, TOPIC, conflictMetadata.partition(), conflictMetadata.offset(), 1);
        awaitCommitted(conflictMetadata, conflictMetadata.offset() + 1);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM worker_execution_registration WHERE task_id = ?",
                Integer.class, conflict.taskId())).isZero();
    }

    @Test
    void shouldKeepKafkaOffsetPendingUntilTransientDatabaseFailureRecovers() throws Exception {
        var message = createMessage("db-retry-worker-ingress");
        String constraint = "chk_test_worker_inbox_retry";
        // 仅拒绝本次动态 fixture，避免共享测试库中的历史 db-retry 记录阻止添加约束。
        jdbcTemplate.execute("ALTER TABLE worker_execution_request_inbox "
                + "ADD CONSTRAINT chk_test_worker_inbox_retry "
                + "CHECK (correlation_id <> '" + message.correlationId() + "')");
        org.apache.kafka.clients.producer.RecordMetadata metadata;
        try {
            metadata = send(message);
            // Leave the database failure in place long enough for the listener to attempt delivery.
            Thread.sleep(2_500L);
            TopicPartition partition = new TopicPartition(metadata.topic(), metadata.partition());
            assertThat(committedOffset(partition)).isLessThanOrEqualTo(metadata.offset());
            assertThat(jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM worker_execution_request_inbox WHERE event_id = ?",
                    Integer.class, message.eventId())).isZero();
            assertThat(jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM worker_execution_registration WHERE task_id = ?",
                    Integer.class, message.taskId())).isZero();
        } finally {
            jdbcTemplate.execute("ALTER TABLE worker_execution_request_inbox DROP CHECK " + constraint);
        }

        // Once MySQL recovers, the same uncommitted Kafka record must be retried and registered.
        awaitCount("SELECT COUNT(*) FROM worker_execution_request_inbox WHERE event_id = ?",
                message.eventId(), 1);
        awaitCount("SELECT COUNT(*) FROM worker_execution_registration WHERE event_id = ?",
                message.eventId(), 1);
        awaitCommitted(metadata, metadata.offset() + 1);
    }

    @Test
    void shouldRollbackInboxAndRegistrationWhenWorkItemInsertFailsAndRetryAfterRecovery() throws Exception {
        var message = createMessage("work-item-insert-failure");
        String constraint = "chk_test_work_item_insert_failure";
        // Scope the temporary fault to this fixture so existing READY rows remain valid
        // when MySQL validates the CHECK constraint at ALTER TABLE time.
        jdbcTemplate.execute("ALTER TABLE worker_execution_work_item "
                + "ADD CONSTRAINT chk_test_work_item_insert_failure "
                + "CHECK (task_id <> '" + message.taskId() + "' OR work_status <> 'READY')");
        org.apache.kafka.clients.producer.RecordMetadata metadata;
        try {
            metadata = send(message);
            Thread.sleep(2_500L);
            TopicPartition partition = new TopicPartition(metadata.topic(), metadata.partition());
            assertThat(committedOffset(partition)).isLessThanOrEqualTo(metadata.offset());
            assertThat(jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM worker_execution_request_inbox WHERE event_id = ?",
                    Integer.class, message.eventId())).isZero();
            assertThat(jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM worker_execution_registration WHERE event_id = ?",
                    Integer.class, message.eventId())).isZero();
            assertThat(jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM worker_execution_work_item WHERE task_id = ? AND attempt_id = ?",
                    Integer.class, message.taskId(), message.attemptId())).isZero();
        } finally {
            jdbcTemplate.execute("ALTER TABLE worker_execution_work_item DROP CHECK " + constraint);
        }

        awaitCount("SELECT COUNT(*) FROM worker_execution_request_inbox WHERE event_id = ?",
                message.eventId(), 1);
        awaitCount("SELECT COUNT(*) FROM worker_execution_registration WHERE event_id = ?",
                message.eventId(), 1);
        awaitCount("SELECT COUNT(*) FROM worker_execution_work_item WHERE task_id = ? AND attempt_id = ?",
                message.taskId(), message.attemptId(), 1);
        awaitCommitted(metadata, metadata.offset() + 1);
    }

    @Test
    void shouldNotAcknowledgeWhenInboxWriteFailsAndShouldRollbackRegistrationTransaction() throws Exception {
        var message = createMessage("db-failure-worker-ingress");
        String constraint = "chk_test_worker_inbox_reject";
        // 与重试场景保持一致，将故障约束限定到本次动态 fixture。
        jdbcTemplate.execute("ALTER TABLE worker_execution_request_inbox "
                + "ADD CONSTRAINT chk_test_worker_inbox_reject "
                + "CHECK (correlation_id <> '" + message.correlationId() + "')");
        try {
            var record = new org.apache.kafka.clients.consumer.ConsumerRecord<>(
                    TOPIC, 0, 999_999L, message.taskId(), message.bytes());
            addRequiredHeaders(record.headers(), message);
            var acknowledgment = mock(org.springframework.kafka.support.Acknowledgment.class);

            assertThatThrownBy(() -> listener.consume(record, acknowledgment))
                    .isInstanceOf(RuntimeException.class);
            verify(acknowledgment, never()).acknowledge();

            assertThat(jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM worker_execution_request_inbox WHERE event_id = ?",
                    Integer.class, message.eventId())).isZero();
            assertThat(jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM worker_execution_registration WHERE task_id = ?",
                    Integer.class, message.taskId())).isZero();
        } finally {
            jdbcTemplate.execute("ALTER TABLE worker_execution_request_inbox DROP CHECK " + constraint);
        }
    }

    @Test
    void shouldRegisterConcurrentDeliveriesOfTheSameEventExactlyOnce() throws Exception {
        var message = createMessage("concurrent-same-event");
        var root = objectMapper.readTree(message.bytes());
        TaskExecutionRequestedPayload payload = objectMapper.treeToValue(
                root.path("payload"), TaskExecutionRequestedPayload.class);
        int callers = 8;
        var ready = new java.util.concurrent.CountDownLatch(callers);
        var start = new java.util.concurrent.CountDownLatch(1);
        var executor = java.util.concurrent.Executors.newFixedThreadPool(callers);
        try {
            var futures = new java.util.ArrayList<java.util.concurrent.Future<ExecutionRequestRegistrationService.RegistrationOutcome>>();
            for (int i = 0; i < callers; i++) {
                final int offset = i;
                futures.add(executor.submit(() -> {
                    ready.countDown();
                    start.await();
                    // This direct service-concurrency test uses synthetic source coordinates.
                    // Keep them outside partition 0, which is populated by the real Kafka tests.
                    return registrations.register(
                            message.eventId(), "task.execution.requested", 1, message.correlationId(),
                            TOPIC, 99, offset, message.bytes(), payload);
                }));
            }
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            var outcomes = new java.util.ArrayList<ExecutionRequestRegistrationService.RegistrationOutcome>();
            for (var future : futures) {
                outcomes.add(future.get(15, TimeUnit.SECONDS));
            }
            assertThat(outcomes).containsExactlyInAnyOrder(
                    ExecutionRequestRegistrationService.RegistrationOutcome.REGISTERED,
                    ExecutionRequestRegistrationService.RegistrationOutcome.DUPLICATE,
                    ExecutionRequestRegistrationService.RegistrationOutcome.DUPLICATE,
                    ExecutionRequestRegistrationService.RegistrationOutcome.DUPLICATE,
                    ExecutionRequestRegistrationService.RegistrationOutcome.DUPLICATE,
                    ExecutionRequestRegistrationService.RegistrationOutcome.DUPLICATE,
                    ExecutionRequestRegistrationService.RegistrationOutcome.DUPLICATE,
                    ExecutionRequestRegistrationService.RegistrationOutcome.DUPLICATE);
            assertThat(jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM worker_execution_request_inbox WHERE event_id = ?",
                    Integer.class, message.eventId())).isEqualTo(1);
            assertThat(jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM worker_execution_registration WHERE event_id = ?",
                    Integer.class, message.eventId())).isEqualTo(1);
            assertThat(jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM worker_execution_work_item WHERE task_id = ? AND attempt_id = ?",
                    Integer.class, message.taskId(), message.attemptId())).isEqualTo(1);
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void shouldRejectDuplicateEventWhenItsWorkItemIsMissing() throws Exception {
        var message = createMessage("missing-work-item-duplicate");
        var metadata = send(message);
        awaitCount("SELECT COUNT(*) FROM worker_execution_work_item WHERE task_id = ? AND attempt_id = ?",
                message.taskId(), message.attemptId(), 1);
        awaitCommitted(metadata, metadata.offset() + 1);

        jdbcTemplate.update("DELETE FROM worker_execution_work_item WHERE task_id = ? AND attempt_id = ?",
                message.taskId(), message.attemptId());
        var root = objectMapper.readTree(message.bytes());
        TaskExecutionRequestedPayload payload = objectMapper.treeToValue(
                root.path("payload"), TaskExecutionRequestedPayload.class);

        assertThatThrownBy(() -> registrations.register(
                message.eventId(), "task.execution.requested", 1, message.correlationId(),
                TOPIC, metadata.partition(), metadata.offset(), message.bytes(), payload))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("EXECUTION_REQUEST_DUPLICATE_REGISTRATION_INCOMPLETE");
    }


    @Test
    void shouldEnforceWorkItemStateFieldChecksForEveryLifecycleState() {
        // Positive rows prove that each documented state shape is accepted by real MySQL.
        WorkItemFixture ready = createWorkItemFixture("constraint-ready");
        insertWorkItem(ready, "READY", 0, null, null, null, null, null, null, null);

        WorkItemFixture claimed = createWorkItemFixture("constraint-claimed");
        insertWorkItem(claimed, "CLAIMED", 1, UUID.randomUUID().toString(), "runner-1",
                dbTimestamp(), dbTimestamp(), null, null, null);

        WorkItemFixture running = createWorkItemFixture("constraint-running");
        insertWorkItem(running, "RUNNING", 1, UUID.randomUUID().toString(), "runner-2",
                dbTimestamp(), dbTimestamp(), dbTimestamp(), null, null);

        WorkItemFixture reported = createWorkItemFixture("constraint-reported");
        insertWorkItem(reported, "RESULT_REPORTED", 1, null, "runner-3",
                dbTimestamp(), null, dbTimestamp(), UUID.randomUUID().toString(), dbTimestamp());

        // Each negative row changes one required field while keeping its registration FK valid.
        WorkItemFixture invalidReady = createWorkItemFixture("constraint-invalid-ready");
        assertThatThrownBy(() -> insertWorkItem(invalidReady, "READY", 1, null, null,
                null, null, null, null, null))
                .isInstanceOf(org.springframework.jdbc.UncategorizedSQLException.class)
                .satisfies(this::assertWorkItemCheckConstraintViolation);

        WorkItemFixture invalidClaimed = createWorkItemFixture("constraint-invalid-claimed");
        assertThatThrownBy(() -> insertWorkItem(invalidClaimed, "CLAIMED", 1,
                UUID.randomUUID().toString(), "runner-invalid-claimed",
                dbTimestamp(), null, null, null, null))
                .isInstanceOf(org.springframework.jdbc.UncategorizedSQLException.class)
                .satisfies(this::assertWorkItemCheckConstraintViolation);

        WorkItemFixture invalidRunning = createWorkItemFixture("constraint-invalid-running");
        assertThatThrownBy(() -> insertWorkItem(invalidRunning, "RUNNING", 1,
                UUID.randomUUID().toString(), "runner-invalid-running",
                dbTimestamp(), dbTimestamp(), null, null, null))
                .isInstanceOf(org.springframework.jdbc.UncategorizedSQLException.class)
                .satisfies(this::assertWorkItemCheckConstraintViolation);

        WorkItemFixture invalidReported = createWorkItemFixture("constraint-invalid-reported");
        assertThatThrownBy(() -> insertWorkItem(invalidReported, "RESULT_REPORTED", 1,
                UUID.randomUUID().toString(), "runner-invalid-reported",
                dbTimestamp(), null, dbTimestamp(), UUID.randomUUID().toString(), dbTimestamp()))
                .isInstanceOf(org.springframework.jdbc.UncategorizedSQLException.class)
                .satisfies(this::assertWorkItemCheckConstraintViolation);

        assertThat(countWorkItem(ready)).isEqualTo(1);
        assertThat(countWorkItem(claimed)).isEqualTo(1);
        assertThat(countWorkItem(running)).isEqualTo(1);
        assertThat(countWorkItem(reported)).isEqualTo(1);
        assertThat(countWorkItem(invalidReady)).isZero();
        assertThat(countWorkItem(invalidClaimed)).isZero();
        assertThat(countWorkItem(invalidRunning)).isZero();
        assertThat(countWorkItem(invalidReported)).isZero();
    }

    @Test
    void shouldEnforceWorkItemAttemptAndRegistrationUniqueness() {
        WorkItemFixture first = createWorkItemFixture("constraint-unique-first");
        insertWorkItem(first, "READY", 0, null, null, null, null, null, null, null);

        WorkItemFixture second = createWorkItemFixture("constraint-unique-second");
        // A distinct, valid Registration ID ensures this failure is the (task_id, attempt_id) key.
        assertThatThrownBy(() -> insertWorkItemWithIdentity(
                first.taskId(), first.attemptId(), second.registrationId(),
                "READY", 0, null, null, null, null, null, null, null))
                .isInstanceOf(org.springframework.dao.DuplicateKeyException.class);

        // A distinct task/attempt pair ensures this failure is the registration_id unique key.
        assertThatThrownBy(() -> insertWorkItemWithIdentity(
                second.taskId(), second.attemptId(), first.registrationId(),
                "READY", 0, null, null, null, null, null, null, null))
                .isInstanceOf(org.springframework.dao.DuplicateKeyException.class);

        assertThat(countWorkItem(first)).isEqualTo(1);
        assertThat(countWorkItem(second)).isZero();
    }

    private WorkItemFixture createWorkItemFixture(String prefix) {
        String taskId = prefix + "-" + UUID.randomUUID().toString().replace("-", "");
        String attemptId = "attempt-" + UUID.randomUUID().toString().replace("-", "");
        String eventId = UUID.randomUUID().toString();
        taskIds.add(taskId);
        eventIds.add(eventId);
        jdbcTemplate.update("""
                INSERT INTO worker_execution_registration
                    (task_id, attempt_id, event_id, fencing_token, pipeline_id, pipeline_version,
                     execution_context, registration_status, registered_at)
                VALUES (?, ?, ?, 1, 'constraint-test-pipeline', 'v1',
                        JSON_OBJECT(), 'REGISTERED', UTC_TIMESTAMP(6))
                """, taskId, attemptId, eventId);
        Long registrationId = jdbcTemplate.queryForObject("""
                SELECT registration_id FROM worker_execution_registration
                WHERE task_id = ? AND attempt_id = ? AND event_id = ?
                """, Long.class, taskId, attemptId, eventId);
        assertThat(registrationId).isNotNull();
        return new WorkItemFixture(taskId, attemptId, registrationId);
    }

    private void insertWorkItem(
            WorkItemFixture fixture, String status, long generation, String claimToken,
            String runnerId, java.sql.Timestamp claimedAt, java.sql.Timestamp leaseUntil,
            java.sql.Timestamp executionStartedAt, String resultEventId,
            java.sql.Timestamp resultReportedAt) {
        insertWorkItemWithIdentity(fixture.taskId(), fixture.attemptId(), fixture.registrationId(),
                status, generation, claimToken, runnerId, claimedAt, leaseUntil,
                executionStartedAt, resultEventId, resultReportedAt);
    }

    private void insertWorkItemWithIdentity(
            String taskId, String attemptId, long registrationId, String status, long generation,
            String claimToken, String runnerId, java.sql.Timestamp claimedAt,
            java.sql.Timestamp leaseUntil, java.sql.Timestamp executionStartedAt,
            String resultEventId, java.sql.Timestamp resultReportedAt) {
        jdbcTemplate.update("""
                INSERT INTO worker_execution_work_item
                    (task_id, attempt_id, registration_id, work_status, available_at,
                     claim_generation, claim_token, runner_id, claimed_at, lease_until,
                     execution_started_at, result_event_id, result_reported_at,
                     created_at, updated_at)
                VALUES (?, ?, ?, ?, UTC_TIMESTAMP(6), ?, ?, ?, ?, ?, ?, ?, ?,
                        UTC_TIMESTAMP(6), UTC_TIMESTAMP(6))
                """, taskId, attemptId, registrationId, status, generation, claimToken,
                runnerId, claimedAt, leaseUntil, executionStartedAt, resultEventId, resultReportedAt);
    }

    private int countWorkItem(WorkItemFixture fixture) {
        return jdbcTemplate.queryForObject("""
                SELECT COUNT(*) FROM worker_execution_work_item
                WHERE task_id = ? AND attempt_id = ?
                """, Integer.class, fixture.taskId(), fixture.attemptId());
    }


    private void assertWorkItemCheckConstraintViolation(Throwable throwable) {
        var sqlException = ((org.springframework.jdbc.UncategorizedSQLException) throwable).getSQLException();
        assertThat(sqlException.getErrorCode()).isEqualTo(3819);
        assertThat(sqlException.getMessage()).contains("chk_worker_work_item_claim_fields");
    }

    private static java.sql.Timestamp dbTimestamp() {
        return java.sql.Timestamp.from(Instant.now());
    }

    private record WorkItemFixture(String taskId, String attemptId, long registrationId) {}

    private Message createMessage(String prefix) throws Exception {
        return createMessageWithEventId(UUID.randomUUID().toString(), prefix);
    }

    private Message createMessageWithEventId(String eventId, String prefix) throws Exception {
        String taskId = prefix + "-" + UUID.randomUUID().toString().replace("-", "");
        String attemptId = "attempt-" + UUID.randomUUID().toString().replace("-", "");
        String correlationId = prefix + "-" + UUID.randomUUID();
        var payload = new TaskExecutionRequestedPayload(
                taskId, attemptId, 1L, "PIPELINE_EXECUTION",
                "pipeline-" + prefix, "v1",
                List.of(new TaskExecutionRequestedPayload.ImmutableReference("input/" + prefix, "v1")),
                List.of());
        var envelope = new PlatformEventEnvelope<>(
                eventId, "task.execution.requested", 1,
                Instant.now(), Instant.now(), "task-control", "task/" + taskId,
                correlationId, null, payload);
        byte[] bytes = objectMapper.writeValueAsBytes(envelope);
        taskIds.add(taskId);
        eventIds.add(eventId);
        return new Message(eventId, taskId, attemptId, correlationId, bytes);
    }

    private org.apache.kafka.clients.producer.RecordMetadata send(Message message) throws Exception {
        var record = new ProducerRecord<String, byte[]>(TOPIC, message.taskId(), message.bytes());
        addRequiredHeaders(record.headers(), message);
        return kafkaTemplate.send(record).get(10, TimeUnit.SECONDS).getRecordMetadata();
    }

    private static void addRequiredHeaders(Headers headers, Message message) {
        headers.add(new RecordHeader("eventId", message.eventId().getBytes(StandardCharsets.UTF_8)));
        headers.add(new RecordHeader("eventType", "task.execution.requested".getBytes(StandardCharsets.UTF_8)));
        headers.add(new RecordHeader("schemaVersion", "1".getBytes(StandardCharsets.UTF_8)));
        headers.add(new RecordHeader("correlationId", message.correlationId().getBytes(StandardCharsets.UTF_8)));
        headers.add(new RecordHeader("content-type",
                "application/json; charset=utf-8".getBytes(StandardCharsets.UTF_8)));
    }

    private void awaitCount(String sql, Object value, int expected) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
        while (System.nanoTime() < deadline) {
            Integer count = jdbcTemplate.queryForObject(sql, Integer.class, value);
            if (count != null && count == expected) return;
            Thread.sleep(50);
        }
        assertThat(jdbcTemplate.queryForObject(sql, Integer.class, value)).isEqualTo(expected);
    }

    private void awaitCount(String sql, Object first, Object second, int expected) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
        while (System.nanoTime() < deadline) {
            Integer count = jdbcTemplate.queryForObject(sql, Integer.class, first, second);
            if (count != null && count == expected) return;
            Thread.sleep(50);
        }
        assertThat(jdbcTemplate.queryForObject(sql, Integer.class, first, second)).isEqualTo(expected);
    }

    private void awaitCount(String sql, Object first, Object second, Object third, int expected) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
        while (System.nanoTime() < deadline) {
            Integer count = jdbcTemplate.queryForObject(sql, Integer.class, first, second, third);
            if (count != null && count == expected) return;
            Thread.sleep(50);
        }
        assertThat(jdbcTemplate.queryForObject(sql, Integer.class, first, second, third)).isEqualTo(expected);
    }

    private long committedOffset(TopicPartition partition) throws Exception {
        Properties properties = new Properties();
        properties.put(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrapServers);
        try (var admin = AdminClient.create(properties)) {
            Map<TopicPartition, OffsetAndMetadata> offsets =
                    admin.listConsumerGroupOffsets(GROUP).partitionsToOffsetAndMetadata()
                            .get(5, TimeUnit.SECONDS);
            OffsetAndMetadata committed = offsets.get(partition);
            return committed == null ? -1L : committed.offset();
        }
    }

    private void awaitCommitted(org.apache.kafka.clients.producer.RecordMetadata metadata, long expectedOffset) throws Exception {
        TopicPartition partition = new TopicPartition(metadata.topic(), metadata.partition());
        Properties properties = new Properties();
        properties.put(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, bootstrapServers);
        try (var admin = AdminClient.create(properties)) {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
            while (System.nanoTime() < deadline) {
                Map<TopicPartition, OffsetAndMetadata> offsets =
                        admin.listConsumerGroupOffsets(GROUP).partitionsToOffsetAndMetadata()
                                .get(5, TimeUnit.SECONDS);
                OffsetAndMetadata committed = offsets.get(partition);
                if (committed != null && committed.offset() >= expectedOffset) return;
                Thread.sleep(50);
            }
        }
        throw new AssertionError("Kafka offset was not committed: " + partition + " >= " + expectedOffset);
    }

    private record Message(String eventId, String taskId, String attemptId, String correlationId, byte[] bytes) {}
    private record QuarantinePosition(int partition, long offset) {}
}
