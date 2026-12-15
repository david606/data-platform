package com.mtx.dataplatform.workerruntime.execution.output;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.SQLException;
import java.util.HexFormat;
import java.util.Objects;

/**
 * <pre>
 * Worker 输出内容不可变登记。
 * 用途：在后续 Doris 写入之前，把一次 Claim 身份固定到一份内容摘要。
 * 1. 每次登记使用专用的 REQUIRES_NEW 事务，不使用全局事务模板，也不加入调用方事务。
 * 2. 正常返回时登记事务已经提交。外层事务之后回滚，不能删除这条登记。
 * 3. 事务内先插入。身份已存在时由唯一键冲突进入同一事务中的读取，避免先查后插。
 * 4. 摘要和 UTF-8 字节数都一致时允许幂等重试；任一不同则拒绝，已有记录保持不变。
 * 5. 只有 MySQL 1213 死锁才重试。Spring 6 起默认按 SQLState 翻译，1213 的 SQLState 是 40001，
 *    实际抛出的是 CannotAcquireLockException。是否重试只看厂商错误码 1213。
 *    1205 锁等待即使类型相同也不重试。唯一键冲突、内容冲突和其它 SQL 异常都原样抛出。
 * 6. 登记成功只固定内容身份。它不表示 Doris 已写入，也不表示 Dataset 已发布。
 *    调用方必须等本方法返回后才能写 Doris。
 * </pre>
 */
@Repository
public class WorkerOutputRegistrationRepository {

    private static final int DEADLOCK_ATTEMPTS = 3;
    private static final int MYSQL_DEADLOCK = 1213;
    private static final int MAX_IDENTITY_LENGTH = 128;

    private final JdbcTemplate jdbc;
    private final TransactionTemplate registrationTransactions;

    public WorkerOutputRegistrationRepository(JdbcTemplate jdbc, PlatformTransactionManager transactionManager) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
        // 全局 TransactionTemplate 保持 REQUIRED。登记必须单独提交，不能改那个共享实例。
        TransactionTemplate template = new TransactionTemplate(
                Objects.requireNonNull(transactionManager, "transactionManager"));
        template.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.registrationTransactions = template;
    }

    /**
     * <pre>
     * 登记一次 Claim 输出的内容摘要。
     * 相同身份和相同内容可以重复调用；相同身份配不同内容抛出不可变冲突。
     * content 按 UTF-8 字节计算摘要和字节数，不按字符数计算。
     * 返回时本次独立事务已提交。调用方此时才可以写 Doris。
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

        PessimisticLockingFailureException lastDeadlock = null;
        for (int attempt = 1; attempt <= DEADLOCK_ATTEMPTS; attempt++) {
            TransactionCompletion completion = new TransactionCompletion();
            try {
                // 死锁异常要等 execute 返回后才捕获。此时 Spring 已经回滚并结束本次事务。
                OutputRegistration registration = registrationTransactions.execute(status -> {
                    TransactionSynchronizationManager.registerSynchronization(completion);
                    return insertOrMatch(
                            taskId, attemptId, fencingToken, claimGeneration, contentSha256, contentSizeBytes);
                });
                if (!completion.committed()) {
                    throw new IllegalStateException("OUTPUT_REGISTRATION_TRANSACTION_NOT_COMMITTED");
                }
                return Objects.requireNonNull(registration, "output registration transaction returned no result");
            } catch (PessimisticLockingFailureException lockingFailure) {
                // 不按异常类型重试。1205 和 1213 都可能是 CannotAcquireLockException。
                if (!mysqlDeadlock(lockingFailure)) {
                    throw lockingFailure;
                }
                if (!completion.rolledBack()) {
                    throw new IllegalStateException("OUTPUT_REGISTRATION_TRANSACTION_NOT_ROLLED_BACK", lockingFailure);
                }
                lastDeadlock = lockingFailure;
            }
        }
        throw Objects.requireNonNull(lastDeadlock, "deadlock retry finished without a deadlock");
    }

    /**
     * 只认 MySQL 厂商错误码 1213。默认翻译器把 SQLState 40001 译成 CannotAcquireLockException，
     * 错误码翻译器则会译成已废弃的 DeadlockLoserDataAccessException。两种异常的 cause 里都有 1213。
     */
    private static boolean mysqlDeadlock(Throwable throwable) {
        Throwable current = throwable;
        while (current != null) {
            if (current instanceof SQLException sql && hasMysqlDeadlockCode(sql)) {
                return true;
            }
            if (current.getCause() == current) {
                return false;
            }
            current = current.getCause();
        }
        return false;
    }

    private static boolean hasMysqlDeadlockCode(SQLException sql) {
        SQLException current = sql;
        while (current != null) {
            if (current.getErrorCode() == MYSQL_DEADLOCK) {
                return true;
            }
            current = current.getNextException();
        }
        return false;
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
        // 与 LocalWorkerOutputWriter 的命名空间一致：1～128 个字符。超长在打开登记事务前拒绝。
        if (taskId == null || taskId.isBlank() || taskId.length() > MAX_IDENTITY_LENGTH) {
            throw new IllegalArgumentException("taskId must be 1 to 128 characters");
        }
        if (attemptId == null || attemptId.isBlank() || attemptId.length() > MAX_IDENTITY_LENGTH) {
            throw new IllegalArgumentException("attemptId must be 1 to 128 characters");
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
     * 记录本次独立事务的完成状态。下一次死锁重试只有在本次已经回滚后才会开始。
     */
    private static final class TransactionCompletion implements TransactionSynchronization {
        private Integer status;

        @Override
        public void afterCompletion(int status) {
            this.status = status;
        }

        private boolean committed() {
            return status != null && status == STATUS_COMMITTED;
        }

        private boolean rolledBack() {
            return status != null && status == STATUS_ROLLED_BACK;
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
