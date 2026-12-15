package com.mtx.dataplatform.workerruntime.execution.output;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 使用真实 MySQL 验证唯一键登记、幂等重试、内容冲突和并发收敛。
 */
@ActiveProfiles("test")
@SpringBootTest(properties = {
        "spring.kafka.listener.auto-startup=false",
        "worker-runtime.outbox.publisher.enabled=false"
})
class WorkerOutputRegistrationRepositoryIntegrationTest {

    @Autowired private JdbcTemplate jdbc;
    @Autowired private PlatformTransactionManager transactionManager;
    @Autowired private WorkerOutputRegistrationRepository registrations;

    private final List<String> taskIds = new ArrayList<>();

    @AfterEach
    void cleanFixtures() {
        for (String taskId : taskIds) {
            jdbc.update("DELETE FROM worker_output_registration WHERE task_id = ?", taskId);
        }
    }

    @Test
    void migrationCreatesTheClaimIdentityUniqueKey() {
        List<String> columns = jdbc.query("""
                SELECT COLUMN_NAME
                FROM information_schema.STATISTICS
                WHERE TABLE_SCHEMA = DATABASE()
                  AND TABLE_NAME = 'worker_output_registration'
                  AND INDEX_NAME = 'uq_worker_output_registration_identity'
                  AND NON_UNIQUE = 0
                ORDER BY SEQ_IN_INDEX
                """, (rs, rowNum) -> rs.getString("COLUMN_NAME"));

        assertThat(columns).containsExactly(
                "task_id", "attempt_id", "fencing_token", "claim_generation");
    }

    @Test
    void registersTheFirstContentUsingUtf8ByteLength() {
        String taskId = taskId("first");
        String content = "A测";

        var registration = registrations.register(taskId, "attempt-1", 7, 1, content);

        assertThat(registration.firstInsert()).isTrue();
        assertThat(registration.contentSha256()).isEqualTo(sha256(content));
        assertThat(registration.contentSizeBytes()).isEqualTo(4);
        assertThat(storedSize(taskId, "attempt-1", 7, 1)).isEqualTo(4);
        assertThat(rowCount(taskId)).isEqualTo(1);
    }

    @Test
    void acceptsTheSameContentWithoutChangingTheOriginalRow() {
        String taskId = taskId("retry");
        var first = registrations.register(taskId, "attempt-1", 7, 1, "same");
        var createdAt = createdAt(taskId, "attempt-1", 7, 1);

        var retry = registrations.register(taskId, "attempt-1", 7, 1, "same");

        assertThat(retry.firstInsert()).isFalse();
        assertThat(retry.contentSha256()).isEqualTo(first.contentSha256());
        assertThat(retry.contentSizeBytes()).isEqualTo(first.contentSizeBytes());
        assertThat(rowCount(taskId)).isEqualTo(1);
        assertThat(createdAt(taskId, "attempt-1", 7, 1)).isEqualTo(createdAt);
    }

    @Test
    void rejectsDifferentContentAndKeepsTheFirstRegistration() {
        String taskId = taskId("conflict");
        var first = registrations.register(taskId, "attempt-1", 7, 1, "first");

        assertThatThrownBy(() -> registrations.register(taskId, "attempt-1", 7, 1, "second"))
                .isInstanceOf(WorkerOutputRegistrationRepository.ImmutableOutputConflictException.class);
        assertThat(storedDigest(taskId, "attempt-1", 7, 1)).isEqualTo(first.contentSha256());
        assertThat(rowCount(taskId)).isEqualTo(1);
    }

    @Test
    void rejectsTheSameDigestWhenTheStoredByteSizeDiffers() {
        String taskId = taskId("size");
        String content = "payload";
        byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
        jdbc.update("""
                INSERT INTO worker_output_registration (
                    task_id, attempt_id, fencing_token, claim_generation,
                    content_sha256, content_size_bytes, created_at
                ) VALUES (?, ?, ?, ?, ?, ?, UTC_TIMESTAMP(6))
                """, taskId, "attempt-1", 7, 1, sha256(content), bytes.length + 1);

        assertThatThrownBy(() -> registrations.register(taskId, "attempt-1", 7, 1, content))
                .isInstanceOf(WorkerOutputRegistrationRepository.ImmutableOutputConflictException.class);
        assertThat(storedSize(taskId, "attempt-1", 7, 1)).isEqualTo(bytes.length + 1);
    }

    @Test
    void registersDistinctClaimIdentitiesIndependently() {
        String taskId = taskId("distinct");

        registrations.register(taskId, "attempt-1", 7, 1, "one");
        registrations.register(taskId, "attempt-1", 7, 2, "two");
        registrations.register(taskId, "attempt-2", 8, 1, "three");

        assertThat(rowCount(taskId)).isEqualTo(3);
    }

    @Test
    void concurrentIdenticalContentConvergesOnOneRegistration() throws Exception {
        String taskId = taskId("same-race");
        List<String> outcomes = runConcurrent(taskId, "same", "same");

        assertThat(outcomes).containsOnly("SUCCESS:same");
        assertThat(rowCount(taskId)).isEqualTo(1);
        assertThat(storedDigest(taskId, "attempt-1", 7, 1)).isEqualTo(sha256("same"));
    }

    @Test
    void concurrentDifferentContentKeepsOnlyTheFirstCommittedRegistration() throws Exception {
        String taskId = taskId("conflict-race");
        List<String> outcomes = runConcurrent(taskId, "alpha", "beta");

        String stored = storedDigest(taskId, "attempt-1", 7, 1);
        String winner = stored.equals(sha256("alpha")) ? "alpha" : "beta";
        String loser = winner.equals("alpha") ? "beta" : "alpha";
        assertThat(stored).isIn(sha256("alpha"), sha256("beta"));
        assertThat(outcomes).containsOnly("SUCCESS:" + winner, "CONFLICT:" + loser);
        assertThat(outcomes.stream().filter(outcome -> outcome.equals("SUCCESS:" + winner)).count()).isEqualTo(4);
        assertThat(outcomes.stream().filter(outcome -> outcome.equals("CONFLICT:" + loser)).count()).isEqualTo(4);
        assertThat(rowCount(taskId)).isEqualTo(1);
    }

    @Test
    void databaseExceptionsStayDatabaseExceptions() {
        String taskId = "a".repeat(65);
        taskIds.add(taskId);

        assertThatThrownBy(() -> registrations.register(taskId, "attempt-1", 7, 1, "payload"))
                .isInstanceOf(DataAccessException.class)
                .isNotInstanceOf(DuplicateKeyException.class)
                .isNotInstanceOf(WorkerOutputRegistrationRepository.ImmutableOutputConflictException.class);
        assertThat(rowCount(taskId)).isZero();
    }

    @Test
    void canRegisterAgainAfterTheRegistrationTransactionRollsBack() {
        String taskId = taskId("rollback");
        TransactionTemplate transactions = new TransactionTemplate(transactionManager);
        transactions.executeWithoutResult(status -> {
            registrations.register(taskId, "attempt-1", 7, 1, "rolled-back");
            status.setRollbackOnly();
        });

        assertThat(rowCount(taskId)).isZero();
        var registration = registrations.register(taskId, "attempt-1", 7, 1, "after-rollback");
        assertThat(registration.firstInsert()).isTrue();
        assertThat(storedDigest(taskId, "attempt-1", 7, 1)).isEqualTo(sha256("after-rollback"));
    }

    private List<String> runConcurrent(String taskId, String left, String right) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(8);
        CountDownLatch ready = new CountDownLatch(8);
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<String>> calls = new ArrayList<>();
            for (int index = 0; index < 8; index++) {
                String content = index < 4 ? left : right;
                calls.add(pool.submit(() -> {
                    ready.countDown();
                    if (!start.await(10, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("REGISTRATION_RACE_START_TIMEOUT");
                    }
                    try {
                        registrations.register(taskId, "attempt-1", 7, 1, content);
                        return "SUCCESS:" + content;
                    } catch (WorkerOutputRegistrationRepository.ImmutableOutputConflictException exception) {
                        return "CONFLICT:" + content;
                    }
                }));
            }
            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            List<String> outcomes = new ArrayList<>();
            for (Future<String> call : calls) {
                outcomes.add(call.get(30, TimeUnit.SECONDS));
            }
            return outcomes;
        } finally {
            pool.shutdownNow();
        }
    }

    private String taskId(String prefix) {
        String taskId = prefix + "-" + UUID.randomUUID().toString().substring(0, 8);
        taskIds.add(taskId);
        return taskId;
    }

    private int rowCount(String taskId) {
        return jdbc.queryForObject(
                "SELECT COUNT(*) FROM worker_output_registration WHERE task_id = ?",
                Integer.class, taskId);
    }

    private String storedDigest(String taskId, String attemptId, long fencingToken, long claimGeneration) {
        return jdbc.queryForObject("""
                SELECT content_sha256
                FROM worker_output_registration
                WHERE task_id = ? AND attempt_id = ? AND fencing_token = ? AND claim_generation = ?
                """, String.class, taskId, attemptId, fencingToken, claimGeneration);
    }

    private long storedSize(String taskId, String attemptId, long fencingToken, long claimGeneration) {
        return jdbc.queryForObject("""
                SELECT content_size_bytes
                FROM worker_output_registration
                WHERE task_id = ? AND attempt_id = ? AND fencing_token = ? AND claim_generation = ?
                """, Long.class, taskId, attemptId, fencingToken, claimGeneration);
    }

    private Object createdAt(String taskId, String attemptId, long fencingToken, long claimGeneration) {
        return jdbc.queryForObject("""
                SELECT created_at
                FROM worker_output_registration
                WHERE task_id = ? AND attempt_id = ? AND fencing_token = ? AND claim_generation = ?
                """, Object.class, taskId, attemptId, fencingToken, claimGeneration);
    }

    private static String sha256(String content) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(content.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception exception) {
            throw new IllegalStateException(exception);
        }
    }
}
