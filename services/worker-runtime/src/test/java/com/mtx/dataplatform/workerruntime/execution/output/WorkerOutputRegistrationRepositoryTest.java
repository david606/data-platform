package com.mtx.dataplatform.workerruntime.execution.output;

import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.ResultSetExtractor;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.ResultSet;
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
        verify(jdbc, never()).update(anyString(), any(), any(), any(), any(), any(), any());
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
        TransactionTemplate transactions = mock(TransactionTemplate.class);
        when(transactions.execute(any())).thenAnswer(invocation -> {
            org.springframework.transaction.support.TransactionCallback<?> callback = invocation.getArgument(0);
            return callback.doInTransaction(mock(org.springframework.transaction.TransactionStatus.class));
        });
        return new WorkerOutputRegistrationRepository(jdbc, transactions);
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
