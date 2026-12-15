package com.mtx.dataplatform.workerruntime.execution.output;

import org.junit.jupiter.api.Test;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DeadlockLoserDataAccessException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.ResultSetExtractor;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.HexFormat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 登记分支的进程内测试。并发唯一键收敛由真实 MySQL 集成测试覆盖。
 */
class WorkerOutputRegistrationRepositoryTest {

    @Test
    void registersUtf8ByteLengthAndDoesNotReadWhenInsertSucceeds() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.update(anyString(), any(), any(), anyLong(), anyLong(), anyString(), anyLong())).thenReturn(1);
        WorkerOutputRegistrationRepository repository = repository(jdbc);

        String content = "A测";
        var registration = repository.register("task-1", "attempt-1", 7, 1, content);

        assertThat(registration.firstInsert()).isTrue();
        assertThat(registration.contentSizeBytes()).isEqualTo(content.getBytes(StandardCharsets.UTF_8).length);
        assertThat(registration.contentSizeBytes()).isEqualTo(4);
        assertThat(registration.contentSha256()).isEqualTo(sha256(content));
        verify(jdbc).update(anyString(), eq("task-1"), eq("attempt-1"), eq(7L), eq(1L),
                eq(registration.contentSha256()), eq(4L));
        verify(jdbc, never()).query(anyString(), any(ResultSetExtractor.class), any(), any(), any(), any());
    }

    @Test
    void acceptsIdempotentRetryWhenStoredDigestAndSizeMatch() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.update(anyString(), any(), any(), anyLong(), anyLong(), anyString(), anyLong()))
                .thenThrow(new DuplicateKeyException("duplicate identity"));
        when(jdbc.query(anyString(), any(ResultSetExtractor.class), any(), any(), anyLong(), anyLong()))
                .thenAnswer(invocation -> stored(invocation.getArgument(1), sha256("same"), 4));
        WorkerOutputRegistrationRepository repository = repository(jdbc);

        var registration = repository.register("task-1", "attempt-1", 7, 1, "same");

        assertThat(registration.firstInsert()).isFalse();
        assertThat(registration.contentSha256()).isEqualTo(sha256("same"));
        assertThat(registration.contentSizeBytes()).isEqualTo(4);
    }

    @Test
    void rejectsDifferentContentAfterDuplicateIdentity() {
        JdbcTemplate jdbc = conflictJdbc(sha256("stored"), 6);
        WorkerOutputRegistrationRepository repository = repository(jdbc);

        assertThatThrownBy(() -> repository.register("task-1", "attempt-1", 7, 1, "other"))
                .isInstanceOf(WorkerOutputRegistrationRepository.ImmutableOutputConflictException.class)
                .hasMessage("IMMUTABLE_OUTPUT_CONFLICT");
    }

    @Test
    void rejectsSameDigestWithDifferentByteSize() {
        String content = "same";
        JdbcTemplate jdbc = conflictJdbc(sha256(content), content.getBytes(StandardCharsets.UTF_8).length + 1);
        WorkerOutputRegistrationRepository repository = repository(jdbc);

        assertThatThrownBy(() -> repository.register("task-1", "attempt-1", 7, 1, content))
                .isInstanceOf(WorkerOutputRegistrationRepository.ImmutableOutputConflictException.class);
    }

    @Test
    void doesNotConvertDatabaseExceptionsIntoContentConflicts() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        DataIntegrityViolationException truncated = new DataIntegrityViolationException("data truncated");
        when(jdbc.update(anyString(), any(), any(), anyLong(), anyLong(), anyString(), anyLong()))
                .thenThrow(truncated);
        WorkerOutputRegistrationRepository repository = repository(jdbc);

        assertThatThrownBy(() -> repository.register("task-1", "attempt-1", 7, 1, "payload"))
                .isSameAs(truncated);
    }

    @Test
    @SuppressWarnings("deprecation")
    void retriesOnlyTheDeadlockAndThrowsTheLastException() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        DeadlockLoserDataAccessException first = deadlock("first");
        DeadlockLoserDataAccessException second = deadlock("second");
        DeadlockLoserDataAccessException third = deadlock("third");
        when(jdbc.update(anyString(), any(), any(), anyLong(), anyLong(), anyString(), anyLong()))
                .thenThrow(first, second, third);
        IndependentTransactionManager transactions = new IndependentTransactionManager();
        WorkerOutputRegistrationRepository repository =
                new WorkerOutputRegistrationRepository(jdbc, transactions);

        assertThatThrownBy(() -> repository.register("task-1", "attempt-1", 7, 1, "payload"))
                .isSameAs(third);
        assertThat(transactions.begun).isEqualTo(3);
    }

    @Test
    void retriesWhenSpringTranslatesDeadlockAsCannotAcquireLock() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        CannotAcquireLockException first = translatedDeadlock("first");
        CannotAcquireLockException second = translatedDeadlock("second");
        CannotAcquireLockException third = translatedDeadlock("third");
        when(jdbc.update(anyString(), any(), any(), anyLong(), anyLong(), anyString(), anyLong()))
                .thenThrow(first, second, third);
        IndependentTransactionManager transactions = new IndependentTransactionManager();
        WorkerOutputRegistrationRepository repository =
                new WorkerOutputRegistrationRepository(jdbc, transactions);

        assertThatThrownBy(() -> repository.register("task-1", "attempt-1", 7, 1, "payload"))
                .isSameAs(third);
        assertThat(transactions.begun).isEqualTo(3);
    }

    @Test
    void doesNotRetryLockWaitTimeout() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        CannotAcquireLockException timeout = new CannotAcquireLockException(
                "lock wait", new SQLException("Lock wait timeout exceeded", "HY000", 1205));
        when(jdbc.update(anyString(), any(), any(), anyLong(), anyLong(), anyString(), anyLong()))
                .thenThrow(timeout);
        IndependentTransactionManager transactions = new IndependentTransactionManager();
        WorkerOutputRegistrationRepository repository =
                new WorkerOutputRegistrationRepository(jdbc, transactions);

        assertThatThrownBy(() -> repository.register("task-1", "attempt-1", 7, 1, "payload"))
                .isSameAs(timeout);
        assertThat(transactions.begun).isEqualTo(1);
    }

    @Test
    void rejectsMissingIdentityAndNullContentBeforeOpeningATransaction() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        WorkerOutputRegistrationRepository repository = repository(jdbc);

        assertThatThrownBy(() -> repository.register(" ", "attempt-1", 7, 1, "x"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> repository.register("task-1", "attempt-1", 0, 1, "x"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> repository.register("task-1", "attempt-1", 7, 0, "x"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> repository.register("task-1", "attempt-1", 7, 1, null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> repository.register("a".repeat(129), "attempt-1", 7, 1, "x"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> repository.register("task-1", "b".repeat(129), 7, 1, "x"))
                .isInstanceOf(IllegalArgumentException.class);
        verify(jdbc, never()).update(anyString(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void acceptsIdentityAtTheWriterLengthLimit() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.update(anyString(), any(), any(), anyLong(), anyLong(), anyString(), anyLong())).thenReturn(1);
        WorkerOutputRegistrationRepository repository = repository(jdbc);
        String taskId = "t".repeat(128);
        String attemptId = "a".repeat(128);

        assertThat(repository.register(taskId, "attempt-1", 7, 1, "payload").firstInsert()).isTrue();
        assertThat(repository.register("task-1", attemptId, 7, 1, "payload").firstInsert()).isTrue();
        verify(jdbc).update(anyString(), eq(taskId), eq("attempt-1"), eq(7L), eq(1L), anyString(), eq(7L));
        verify(jdbc).update(anyString(), eq("task-1"), eq(attemptId), eq(7L), eq(1L), anyString(), eq(7L));
    }

    private static JdbcTemplate conflictJdbc(String storedDigest, long storedSize) {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.update(anyString(), any(), any(), anyLong(), anyLong(), anyString(), anyLong()))
                .thenThrow(new DuplicateKeyException("duplicate identity"));
        when(jdbc.query(anyString(), any(ResultSetExtractor.class), any(), any(), anyLong(), anyLong()))
                .thenAnswer(invocation -> stored(invocation.getArgument(1), storedDigest, storedSize));
        return jdbc;
    }

    private static Object stored(ResultSetExtractor<?> extractor, String digest, long size) throws Exception {
        ResultSet row = mock(ResultSet.class);
        when(row.next()).thenReturn(true);
        when(row.getString("content_sha256")).thenReturn(digest);
        when(row.getLong("content_size_bytes")).thenReturn(size);
        return extractor.extractData(row);
    }

    private static WorkerOutputRegistrationRepository repository(JdbcTemplate jdbc) {
        return new WorkerOutputRegistrationRepository(jdbc, new IndependentTransactionManager());
    }

    /**
     * 单元测试里的事务管理器。它要求登记传播级别是 REQUIRES_NEW，并走完 Spring 的提交和回滚回调。
     */
    @SuppressWarnings("deprecation")
    private static DeadlockLoserDataAccessException deadlock(String message) {
        return new DeadlockLoserDataAccessException(message, mysqlDeadlock());
    }

    /**
     * Spring 6 起默认 SQLState 翻译把 MySQL 1213 变成 CannotAcquireLockException。
     */
    private static CannotAcquireLockException translatedDeadlock(String message) {
        return new CannotAcquireLockException(message, mysqlDeadlock());
    }

    private static SQLException mysqlDeadlock() {
        return new SQLException("Deadlock found when trying to get lock", "40001", 1213);
    }

    private static final class IndependentTransactionManager extends AbstractPlatformTransactionManager {
        private int begun;

        @Override
        protected Object doGetTransaction() {
            return new Object();
        }

        @Override
        protected void doBegin(Object transaction, TransactionDefinition definition) {
            begun++;
            if (definition.getPropagationBehavior() != TransactionDefinition.PROPAGATION_REQUIRES_NEW) {
                throw new IllegalStateException("registration transaction must use REQUIRES_NEW");
            }
        }

        @Override
        protected void doCommit(DefaultTransactionStatus status) {
        }

        @Override
        protected void doRollback(DefaultTransactionStatus status) {
        }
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
