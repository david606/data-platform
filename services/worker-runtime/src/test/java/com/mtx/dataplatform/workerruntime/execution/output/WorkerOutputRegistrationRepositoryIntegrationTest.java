package com.mtx.dataplatform.workerruntime.execution.output;

import com.mtx.dataplatform.workerruntime.DisableWorkerRunner;
import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DelegatingDataSource;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

import javax.sql.DataSource;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 使用真实 MySQL 验证唯一键登记、独立事务提交、死锁重试和并发收敛。
 */
@ActiveProfiles("test")
@SpringBootTest(properties = {
        "spring.kafka.listener.auto-startup=false",
        "worker-runtime.outbox.publisher.enabled=false"
})
class WorkerOutputRegistrationRepositoryIntegrationTest implements DisableWorkerRunner {

    private static final String TEST_LOG = "worker_output_registration_test_log";
    private static final String TEST_PROBE = "worker_output_registration_test_probe";
    private static final String DEADLOCK_OBSERVED = "deadlock-1213";

    @Autowired private JdbcTemplate jdbc;
    @Autowired private DataSource dataSource;
    @Autowired private PlatformTransactionManager transactionManager;
    @Autowired private WorkerOutputRegistrationRepository registrations;

    private final List<String> taskIds = new ArrayList<>();

    @AfterEach
    void cleanFixtures() {
        dropLockFixtures();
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
    void identityColumnsAreAsciiVarchar128() {
        List<ColumnLimit> columns = jdbc.query("""
                SELECT COLUMN_NAME, CHARACTER_MAXIMUM_LENGTH, IS_NULLABLE,
                       CHARACTER_SET_NAME, COLLATION_NAME
                FROM information_schema.COLUMNS
                WHERE TABLE_SCHEMA = DATABASE()
                  AND TABLE_NAME = 'worker_output_registration'
                  AND COLUMN_NAME IN ('task_id', 'attempt_id')
                ORDER BY COLUMN_NAME
                """, (rs, rowNum) -> new ColumnLimit(
                        rs.getString("COLUMN_NAME"),
                        rs.getInt("CHARACTER_MAXIMUM_LENGTH"),
                        rs.getString("IS_NULLABLE"),
                        rs.getString("CHARACTER_SET_NAME"),
                        rs.getString("COLLATION_NAME")));

        assertThat(columns).containsExactly(
                new ColumnLimit("attempt_id", 128, "NO", "ascii", "ascii_bin"),
                new ColumnLimit("task_id", 128, "NO", "ascii", "ascii_bin"));
    }

    @Test
    void registersTaskIdAndAttemptIdAt128Characters() {
        String taskId = "t".repeat(128);
        String attemptId = "a".repeat(128);
        taskIds.add(taskId);
        taskIds.add("task-128");

        var byTask = registrations.register(taskId, "attempt-1", 7, 1, "task-boundary");
        var byAttempt = registrations.register("task-128", attemptId, 7, 1, "attempt-boundary");

        assertThat(byTask.firstInsert()).isTrue();
        assertThat(byAttempt.firstInsert()).isTrue();
        assertThat(storedDigest(taskId, "attempt-1", 7, 1)).isEqualTo(byTask.contentSha256());
        assertThat(storedDigest("task-128", attemptId, 7, 1)).isEqualTo(byAttempt.contentSha256());
    }

    @Test
    void rejectsIdentityLongerThan128CharactersBeforeWriting() {
        String taskId = "t".repeat(129);
        String attemptId = "a".repeat(129);
        taskIds.add(taskId);
        taskIds.add("task-129");

        assertThatThrownBy(() -> registrations.register(taskId, "attempt-1", 7, 1, "too-long-task"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> registrations.register("task-129", attemptId, 7, 1, "too-long-attempt"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(rowCount(taskId)).isZero();
        assertThat(rowCount("task-129")).isZero();
    }

    @Test
    void commitsRegistrationBeforeReturning() {
        String taskId = taskId("committed");

        var registration = registrations.register(taskId, "attempt-1", 7, 1, "durable");

        assertThat(registration.firstInsert()).isTrue();
        assertThat(countOnNewConnection(taskId)).isEqualTo(1);
    }

    @Test
    void keepsCommittedRegistrationWhenOuterTransactionRollsBack() {
        String taskId = taskId("outer-rollback");
        TransactionTemplate outer = new TransactionTemplate(transactionManager);

        outer.executeWithoutResult(status -> {
            var registration = registrations.register(taskId, "attempt-1", 7, 1, "kept");
            assertThat(registration.firstInsert()).isTrue();
            assertThat(countOnNewConnection(taskId)).isEqualTo(1);
            status.setRollbackOnly();
        });

        assertThat(countOnNewConnection(taskId)).isEqualTo(1);
        assertThat(storedDigest(taskId, "attempt-1", 7, 1)).isEqualTo(sha256("kept"));
        assertThatThrownBy(() -> registrations.register(taskId, "attempt-1", 7, 1, "changed"))
                .isInstanceOf(WorkerOutputRegistrationRepository.ImmutableOutputConflictException.class);
    }

    @Test
    void registersWhileAnOuterTransactionIsStillOpen() {
        String taskId = taskId("outer-open");
        TransactionTemplate outer = new TransactionTemplate(transactionManager);

        outer.executeWithoutResult(status -> {
            var registration = registrations.register(taskId, "attempt-1", 7, 1, "visible");
            assertThat(registration.firstInsert()).isTrue();
            assertThat(countOnNewConnection(taskId)).isEqualTo(1);
        });

        assertThat(rowCount(taskId)).isEqualTo(1);
        assertThat(storedDigest(taskId, "attempt-1", 7, 1)).isEqualTo(sha256("visible"));
    }

    @Test
    void deadlockRetriesInNewTransactionsThenThrowsTheOriginalException() throws Exception {
        installLockFixtures();
        // 登记事务只更新 InnoDB。写 MyISAM 会让它在死锁仲裁里变重，1213 就会落到对手连接上。
        // 每一轮都等对手先持有第 2 行并累计更多 undo，再由登记事务补上第 1 行并回头锁第 2 行。
        // 对手整笔回滚后才会开始下一轮，所以下一次 register 拿到的是新的 REQUIRES_NEW 事务。
        BlockingQueue<Integer> controllerArmed = new ArrayBlockingQueue<>(1);
        BlockingQueue<Integer> registrationHoldsRow1 = new ArrayBlockingQueue<>(1);
        BlockingQueue<Integer> controllerRequestsRow1 = new ArrayBlockingQueue<>(1);
        LockStepDataSource stepping = new LockStepDataSource(dataSource, connection -> {
            if (controllerArmed.poll(10, TimeUnit.SECONDS) == null) {
                throw new IllegalStateException("REGISTRATION_DEADLOCK_ARM_TIMEOUT");
            }
            try (Statement statement = connection.createStatement()) {
                statement.execute("SET SESSION innodb_lock_wait_timeout = 8");
                statement.executeUpdate("UPDATE " + TEST_PROBE + " SET v = v + 1 WHERE id = 1");
            }
            if (!registrationHoldsRow1.offer(1, 10, TimeUnit.SECONDS)) {
                throw new IllegalStateException("REGISTRATION_DEADLOCK_SIGNAL_TIMEOUT");
            }
            if (controllerRequestsRow1.poll(10, TimeUnit.SECONDS) == null) {
                throw new IllegalStateException("REGISTRATION_DEADLOCK_CONTROLLER_TIMEOUT");
            }
            try (Statement statement = connection.createStatement()) {
                statement.executeUpdate("UPDATE " + TEST_PROBE + " SET v = v + 1 WHERE id = 2");
            }
        });
        ObservingTransactionManager observing = observingManager(stepping);
        WorkerOutputRegistrationRepository probed =
                new WorkerOutputRegistrationRepository(new JdbcTemplate(stepping), observing);
        String taskId = taskId("deadlock");
        AtomicReference<Throwable> controllerFailure = new AtomicReference<>();
        Thread controller = new Thread(
                () -> holdHeavierTransactionUntilThreeDeadlocks(
                        controllerArmed, registrationHoldsRow1, controllerRequestsRow1, controllerFailure),
                "registration-deadlock-controller");
        controller.setDaemon(true);
        controller.start();

        Throwable thrown = null;
        try {
            probed.register(taskId, "attempt-1", 7, 1, "deadlocked");
        } catch (Throwable exception) {
            thrown = exception;
        } finally {
            controller.join(20_000);
            dataSource.unwrap(HikariDataSource.class).getHikariPoolMXBean().softEvictConnections();
        }

        assertThat(controller.isAlive()).isFalse();
        assertThat(controllerFailure.get()).isNull();
        // Spring 默认把 SQLState 40001 译成 CannotAcquireLockException。原始异常的厂商错误码仍是 1213。
        assertThat(thrown).isInstanceOf(PessimisticLockingFailureException.class);
        assertThat(sqlErrorCode(thrown)).isEqualTo(1213);
        assertThat(observing.begun).isEqualTo(3);
        assertThat(observing.committed).isZero();
        assertThat(observing.rolledBack).isEqualTo(3);
        assertThat(observing.propagations).containsOnly(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        assertThat(logCount(DEADLOCK_OBSERVED)).isEqualTo(3);
        assertThat(rowCount(taskId)).isZero();
    }

    @Test
    void lockWaitTimeoutIsNotRetriedAsADeadlock() throws Exception {
        installLockFixtures();
        LockStepDataSource stepping = new LockStepDataSource(dataSource, List.of(
                "SET SESSION innodb_lock_wait_timeout = 1",
                "INSERT INTO " + TEST_LOG + " (phase) VALUES ('lock-wait')",
                "UPDATE " + TEST_PROBE + " SET v = v + 1 WHERE id = 1"));
        ObservingTransactionManager observing = observingManager(stepping);
        WorkerOutputRegistrationRepository probed =
                new WorkerOutputRegistrationRepository(new JdbcTemplate(stepping), observing);
        String taskId = taskId("lock-wait");
        CountDownLatch locked = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        Thread holder = new Thread(() -> holdProbeRow(locked, release), "registration-lock-holder");
        holder.setDaemon(true);
        holder.start();
        assertThat(locked.await(10, TimeUnit.SECONDS)).isTrue();

        long startedAt = System.nanoTime();
        Throwable thrown = null;
        try {
            probed.register(taskId, "attempt-1", 7, 1, "waiting");
        } catch (Throwable exception) {
            thrown = exception;
        } finally {
            release.countDown();
            holder.join(10_000);
            dataSource.unwrap(HikariDataSource.class).getHikariPoolMXBean().softEvictConnections();
        }

        assertThat(thrown).isInstanceOf(CannotAcquireLockException.class);
        assertThat(sqlErrorCode(thrown)).isEqualTo(1205);
        assertThat(observing.begun).isEqualTo(1);
        assertThat(observing.rolledBack).isEqualTo(1);
        assertThat(observing.committed).isZero();
        assertThat(logCount("lock-wait")).isEqualTo(1);
        assertThat(rowCount(taskId)).isZero();
        assertThat(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedAt)).isLessThan(2_500);
    }

    @Test
    void contentConflictDoesNotRetryTheTransaction() {
        String taskId = taskId("conflict-once");
        registrations.register(taskId, "attempt-1", 7, 1, "first");
        ObservingTransactionManager observing = new ObservingTransactionManager(transactionManager);
        WorkerOutputRegistrationRepository probed =
                new WorkerOutputRegistrationRepository(jdbc, observing);

        assertThatThrownBy(() -> probed.register(taskId, "attempt-1", 7, 1, "second"))
                .isInstanceOf(WorkerOutputRegistrationRepository.ImmutableOutputConflictException.class);

        assertThat(observing.begun).isEqualTo(1);
        assertThat(observing.rolledBack).isEqualTo(1);
        assertThat(observing.committed).isZero();
        assertThat(observing.propagations).containsOnly(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        assertThat(rowCount(taskId)).isEqualTo(1);
        assertThat(storedDigest(taskId, "attempt-1", 7, 1)).isEqualTo(sha256("first"));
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

    /**
     * 锁冲突辅助表只在本测试类创建，不进入生产迁移。
     */
    private void installLockFixtures() {
        dropLockFixtures();
        jdbc.execute("""
                CREATE TABLE worker_output_registration_test_probe (
                    id INT NOT NULL PRIMARY KEY,
                    v INT NOT NULL
                ) ENGINE=InnoDB
                """);
        jdbc.execute("""
                CREATE TABLE worker_output_registration_test_log (
                    log_id INT NOT NULL AUTO_INCREMENT PRIMARY KEY,
                    phase VARCHAR(32) NOT NULL
                ) ENGINE=MyISAM
                """);
        jdbc.update("INSERT INTO worker_output_registration_test_probe (id, v) VALUES (1, 0), (2, 0)");
    }

    private void dropLockFixtures() {
        jdbc.execute("DROP TABLE IF EXISTS " + TEST_LOG);
        jdbc.execute("DROP TABLE IF EXISTS " + TEST_PROBE);
    }

    private static ObservingTransactionManager observingManager(DataSource stepping) {
        return new ObservingTransactionManager(new DataSourceTransactionManager(stepping));
    }

    private void holdHeavierTransactionUntilThreeDeadlocks(
            BlockingQueue<Integer> controllerArmed,
            BlockingQueue<Integer> registrationHoldsRow1,
            BlockingQueue<Integer> controllerRequestsRow1,
            AtomicReference<Throwable> failure
    ) {
        try (Connection connection = dataSource.getConnection();
             Statement statement = connection.createStatement()) {
            statement.execute("SET SESSION innodb_lock_wait_timeout = 8");
            for (int cycle = 1; cycle <= 3; cycle++) {
                connection.setAutoCommit(false);
                try {
                    statement.executeUpdate("UPDATE " + TEST_PROBE + " SET v = v + 1 WHERE id = 2");
                    for (int update = 0; update < 16; update++) {
                        statement.executeUpdate("UPDATE " + TEST_PROBE + " SET v = v + 1 WHERE id = 2");
                    }
                    if (!controllerArmed.offer(cycle, 10, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("CONTROLLER_ARM_TIMEOUT");
                    }
                    if (registrationHoldsRow1.poll(10, TimeUnit.SECONDS) == null) {
                        throw new IllegalStateException("CONTROLLER_WAIT_FOR_ROW1_TIMEOUT");
                    }
                    if (!controllerRequestsRow1.offer(cycle, 10, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("CONTROLLER_SIGNAL_TIMEOUT");
                    }
                    statement.executeUpdate("UPDATE " + TEST_PROBE + " SET v = v + 1 WHERE id = 1");
                    statement.executeUpdate(
                            "INSERT INTO " + TEST_LOG + " (phase) VALUES ('" + DEADLOCK_OBSERVED + "')");
                } finally {
                    connection.rollback();
                }
            }
        } catch (SQLException | RuntimeException | InterruptedException exception) {
            failure.set(exception);
            if (exception instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private void holdProbeRow(CountDownLatch locked, CountDownLatch release) {
        try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            try (Statement statement = connection.createStatement()) {
                statement.executeUpdate("UPDATE " + TEST_PROBE + " SET v = v + 1 WHERE id = 1");
            }
            locked.countDown();
            if (!release.await(30, TimeUnit.SECONDS)) {
                throw new IllegalStateException("REGISTRATION_LOCK_HOLD_TIMEOUT");
            }
            connection.rollback();
        } catch (SQLException | RuntimeException exception) {
            locked.countDown();
            throw new IllegalStateException(exception);
        } catch (InterruptedException exception) {
            locked.countDown();
            Thread.currentThread().interrupt();
            throw new IllegalStateException(exception);
        }
    }

    private int logCount(String phase) {
        return jdbc.queryForObject(
                "SELECT COUNT(*) FROM " + TEST_LOG + " WHERE phase = ?",
                Integer.class, phase);
    }

    private int countOnNewConnection(String taskId) {
        try (Connection connection = dataSource.getConnection();
             java.sql.PreparedStatement statement = connection.prepareStatement(
                     "SELECT COUNT(*) FROM worker_output_registration WHERE task_id = ?")) {
            connection.setAutoCommit(true);
            statement.setString(1, taskId);
            try (ResultSet result = statement.executeQuery()) {
                result.next();
                return result.getInt(1);
            }
        } catch (SQLException exception) {
            throw new IllegalStateException(exception);
        }
    }

    private static int sqlErrorCode(Throwable throwable) {
        Throwable current = throwable;
        while (current != null) {
            if (current instanceof SQLException sqlException && sqlException.getErrorCode() != 0) {
                return sqlException.getErrorCode();
            }
            current = current.getCause();
        }
        throw new IllegalStateException("no SQL error code", throwable);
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

    /**
     * 包住真实事务管理器，记录每次独立事务的传播级别、提交和回滚。
     */
    private static final class ObservingTransactionManager implements PlatformTransactionManager {
        private final PlatformTransactionManager delegate;
        private final List<Integer> propagations = new ArrayList<>();
        private int begun;
        private int committed;
        private int rolledBack;

        private ObservingTransactionManager(PlatformTransactionManager delegate) {
            this.delegate = delegate;
        }

        @Override
        public TransactionStatus getTransaction(TransactionDefinition definition) {
            propagations.add(definition == null
                    ? TransactionDefinition.PROPAGATION_REQUIRED
                    : definition.getPropagationBehavior());
            begun++;
            return delegate.getTransaction(definition);
        }

        @Override
        public void commit(TransactionStatus status) {
            delegate.commit(status);
            committed++;
        }

        @Override
        public void rollback(TransactionStatus status) {
            delegate.rollback(status);
            rolledBack++;
        }
    }

    /**
     * 在登记事务里、INSERT 真正执行之前运行测试动作。只存在于集成测试。
     */
    @FunctionalInterface
    private interface RegistrationPrelude {
        void beforeInsert(Connection connection) throws Exception;
    }

    /**
     * 只在登记 INSERT 之前执行测试 SQL，用来制造真实的死锁或锁等待。
     */
    private static final class LockStepDataSource extends DelegatingDataSource {
        private final List<String> beforeRegistrationInsert;
        private final RegistrationPrelude prelude;

        private LockStepDataSource(DataSource delegate, List<String> beforeRegistrationInsert) {
            this(delegate, beforeRegistrationInsert, null);
        }

        private LockStepDataSource(DataSource delegate, RegistrationPrelude prelude) {
            this(delegate, List.of(), prelude);
        }

        private LockStepDataSource(
                DataSource delegate,
                List<String> beforeRegistrationInsert,
                RegistrationPrelude prelude
        ) {
            super(delegate);
            this.beforeRegistrationInsert = beforeRegistrationInsert;
            this.prelude = prelude;
        }

        @Override
        public Connection getConnection() throws SQLException {
            return wrap(super.getConnection());
        }

        @Override
        public Connection getConnection(String username, String password) throws SQLException {
            return wrap(super.getConnection(username, password));
        }

        private Connection wrap(Connection target) {
            return (Connection) Proxy.newProxyInstance(
                    Connection.class.getClassLoader(),
                    new Class<?>[] {Connection.class},
                    (proxy, method, args) -> {
                    Object result = invoke(method, target, args);
                    if ("prepareStatement".equals(method.getName())
                            && args != null
                            && args.length > 0
                            && args[0] instanceof String sql
                            && sql.contains("INSERT INTO worker_output_registration")) {
                        return wrapStatement((PreparedStatement) result, target);
                    }
                    return result;
                });
        }

        private PreparedStatement wrapStatement(PreparedStatement target, Connection connection) {
            AtomicBoolean started = new AtomicBoolean();
            return (PreparedStatement) Proxy.newProxyInstance(
                    PreparedStatement.class.getClassLoader(),
                    new Class<?>[] {PreparedStatement.class},
                    (proxy, method, args) -> {
                        if (method.getName().startsWith("execute") && started.compareAndSet(false, true)) {
                            runBeforeInsert(connection);
                        }
                        return invoke(method, target, args);
                    });
        }

        private void runBeforeInsert(Connection connection) throws Exception {
            if (prelude != null) {
                prelude.beforeInsert(connection);
                return;
            }
            try (Statement statement = connection.createStatement()) {
                for (String sql : beforeRegistrationInsert) {
                    runPrelude(statement, sql);
                }
            }
        }

        private static void runPrelude(Statement statement, String sql) throws SQLException {
            if (sql.regionMatches(true, 0, "SELECT", 0, 6)) {
                try (ResultSet result = statement.executeQuery(sql)) {
                    while (result.next()) {
                        // GET_LOCK / RELEASE_LOCK 的结果必须读完，否则同一连接不能执行下一条语句。
                    }
                }
                return;
            }
            statement.executeUpdate(sql);
        }

        private static Object invoke(java.lang.reflect.Method method, Object target, Object[] args) throws Throwable {
            try {
                return method.invoke(target, args == null ? new Object[0] : args);
            } catch (InvocationTargetException exception) {
                throw exception.getCause();
            }
        }
    }

    private record ColumnLimit(
            String name,
            int maximumLength,
            String nullable,
            String characterSet,
            String collation
    ) {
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
