package com.mtx.dataplatform.workerruntime.execution.output;

import org.springframework.dao.CannotAcquireLockException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Objects;

/**
 * <pre>
 * Worker 输出内容不可变登记。
 * 用途：在后续 Doris 写入之前，把一次 Claim 身份固定到一份内容摘要。
 * 1. 事务内先插入。身份已存在时由唯一键冲突进入同一事务中的读取，避免先查后插。
 * 2. 摘要和 UTF-8 字节数都一致时允许幂等重试；任一不同则拒绝，已有记录保持不变。
 * 3. 只有唯一键冲突才比较内容。死锁会换新事务重试；重试后仍失败，以及其他数据库异常，都原样抛出。
 * 4. 登记成功只固定内容身份。它不表示 Doris 已写入，也不表示 Dataset 已发布。
 * </pre>
 */
@Repository
public class WorkerOutputRegistrationRepository {

    private static final int DEADLOCK_ATTEMPTS = 3;

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;

    public WorkerOutputRegistrationRepository(JdbcTemplate jdbc, TransactionTemplate transactions) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
        this.transactions = Objects.requireNonNull(transactions, "transactions");
    }

    /**
     * <pre>
     * 登记一次 Claim 输出的内容摘要。
     * 相同身份和相同内容可以重复调用；相同身份配不同内容抛出不可变冲突。
     * content 按 UTF-8 字节计算摘要和字节数，不按字符数计算。
     * </pre>
     */
    public OutputRegistration register(
            String taskId,
            String attemptId,
            long fencingToken,
            long claimGeneration,
            String content
    ) {
        validateIdentity(taskId, attemptId, fencingToken, claimGeneration);
        if (content == null) {
            throw new IllegalArgumentException("content must not be null");
        }
        byte[] contentBytes = content.getBytes(StandardCharsets.UTF_8);
        String contentSha256 = sha256(contentBytes);
        long contentSizeBytes = contentBytes.length;

        // InnoDB 在并发插入同一唯一键时可能回滚其中一个事务。必须开启新事务重试，不能在已回滚的事务里继续。
        for (int attempt = 1; ; attempt++) {
            try {
                OutputRegistration registration = transactions.execute(status -> insertOrMatch(
                        taskId, attemptId, fencingToken, claimGeneration, contentSha256, contentSizeBytes));
                return Objects.requireNonNull(registration, "output registration transaction returned no result");
            } catch (CannotAcquireLockException deadlock) {
                if (attempt >= DEADLOCK_ATTEMPTS) {
                    throw deadlock;
                }
            }
        }
    }

    private OutputRegistration insertOrMatch(
            String taskId,
            String attemptId,
            long fencingToken,
            long claimGeneration,
            String contentSha256,
            long contentSizeBytes
    ) {
        try {
            int inserted = jdbc.update("""
                    INSERT INTO worker_output_registration (
                        task_id, attempt_id, fencing_token, claim_generation,
                        content_sha256, content_size_bytes, created_at
                    ) VALUES (?, ?, ?, ?, ?, ?, UTC_TIMESTAMP(6))
                    """,
                    taskId, attemptId, fencingToken, claimGeneration, contentSha256, contentSizeBytes);
            if (inserted != 1) {
                throw new IllegalStateException("OUTPUT_REGISTRATION_INSERT_COUNT");
            }
            return new OutputRegistration(contentSha256, contentSizeBytes, true);
        } catch (DuplicateKeyException existingRegistration) {
            // 唯一键冲突只说明身份已有登记。记录插入后不再更新，普通读取即可比较，不必再加锁。
            RegisteredContent stored = readExisting(taskId, attemptId, fencingToken, claimGeneration);
            if (stored == null) {
                throw new IllegalStateException("OUTPUT_REGISTRATION_ROW_MISSING", existingRegistration);
            }
            if (contentSha256.equals(stored.contentSha256())
                    && contentSizeBytes == stored.contentSizeBytes()) {
                return new OutputRegistration(stored.contentSha256(), stored.contentSizeBytes(), false);
            }
            throw new ImmutableOutputConflictException();
        }
    }

    private RegisteredContent readExisting(
            String taskId,
            String attemptId,
            long fencingToken,
            long claimGeneration
    ) {
        return jdbc.query("""
                SELECT content_sha256, content_size_bytes
                FROM worker_output_registration
                WHERE task_id = ?
                  AND attempt_id = ?
                  AND fencing_token = ?
                  AND claim_generation = ?
                """,
                rs -> rs.next()
                        ? new RegisteredContent(rs.getString("content_sha256"), rs.getLong("content_size_bytes"))
                        : null,
                taskId, attemptId, fencingToken, claimGeneration);
    }

    private static void validateIdentity(
            String taskId,
            String attemptId,
            long fencingToken,
            long claimGeneration
    ) {
        if (taskId == null || taskId.isBlank()) {
            throw new IllegalArgumentException("taskId must not be blank");
        }
        if (attemptId == null || attemptId.isBlank()) {
            throw new IllegalArgumentException("attemptId must not be blank");
        }
        if (fencingToken < 1) {
            throw new IllegalArgumentException("fencingToken must be positive");
        }
        if (claimGeneration < 1) {
            throw new IllegalArgumentException("claimGeneration must be positive");
        }
    }

    private static String sha256(byte[] content) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }

    /**
     * 一次登记的内容身份。firstInsert 为 false 表示命中了已有的相同内容，可以继续重试 Doris 写入。
     */
    public record OutputRegistration(String contentSha256, long contentSizeBytes, boolean firstInsert) {
    }

    /**
     * 相同 Claim 身份已经绑定了不同的内容摘要或字节数。
     */
    public static final class ImmutableOutputConflictException extends RuntimeException {
        public ImmutableOutputConflictException() {
            super("IMMUTABLE_OUTPUT_CONFLICT");
        }
    }

    private record RegisteredContent(String contentSha256, long contentSizeBytes) {
    }
}
