package com.mtx.dataplatform.workerruntime.execution.output;

import org.springframework.jdbc.core.JdbcTemplate;

import javax.sql.DataSource;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * <pre>
 * Doris 物理输出写入。
 * 用途：把一次 Worker Attempt 的原始输出插入 data_platform_poc.poc_events。
 * 1. 不实现 WorkerOutputWriter，因此不会成为结果提交链路里的生产输出 Bean。
 * 2. 不调用 MySQL 登记，不校验 Claim，不注册 Manifest，也不做 Validation 或 Publication。
 * 3. 输出原文按 UTF-8 字节原样绑定。不解析 JSON，不截断，超过 10,485,760 字节时拒绝。
 * 4. Locator 只由数据库、表和 Claim 身份组成，不接受调用方传入，也不包含 JDBC 地址或口令。
 * 5. 读取只按四段身份 SELECT 原文。无记录与多行分开处理，不改写已有行。
 * </pre>
 */
public class DorisWorkerOutputWriter {

    static final int MAX_CONTENT_BYTES = 10_485_760;
    static final int MAX_IDENTITY_LENGTH = 128;
    static final String INSERT_SQL = """
            INSERT INTO data_platform_poc.poc_events (
                task_id,
                attempt_id,
                fencing_token,
                claim_generation,
                output_content
            ) VALUES (?, ?, ?, ?, ?)
            """;
    static final String SELECT_SQL = """
            SELECT output_content
            FROM data_platform_poc.poc_events
            WHERE task_id = ?
              AND attempt_id = ?
              AND fencing_token = ?
              AND claim_generation = ?
            """;

    private static final Pattern SAFE_SEGMENT = Pattern.compile("[A-Za-z0-9_-][A-Za-z0-9._-]{0,127}");
    private static final String LOCATOR_PREFIX = "doris://data_platform_poc/poc_events/";

    private final DataSource dataSource;
    private final JdbcTemplate jdbc;

    public DorisWorkerOutputWriter(DataSource dorisDataSource) {
        this.dataSource = Objects.requireNonNull(dorisDataSource, "dorisDataSource");
        this.jdbc = new JdbcTemplate(this.dataSource);
    }

    DorisWorkerOutputWriter(JdbcTemplate jdbc) {
        this.jdbc = Objects.requireNonNull(jdbc, "jdbc");
        this.dataSource = null;
    }

    /**
     * 写入一条物理记录。身份或内容不合法时不会取得数据库连接。
     * JDBC 失败原样抛出，不返回 locator。
     */
    public PhysicalOutput write(
            String taskId,
            String attemptId,
            long fencingToken,
            long claimGeneration,
            String outputContent
    ) {
        validateIdentity(taskId, attemptId, fencingToken, claimGeneration);
        if (outputContent == null) {
            throw new IllegalArgumentException("outputContent must not be null");
        }
        byte[] contentBytes = outputContent.getBytes(StandardCharsets.UTF_8);
        if (contentBytes.length > MAX_CONTENT_BYTES) {
            throw new IllegalArgumentException("outputContent must be at most 10485760 UTF-8 bytes");
        }
        jdbc.update(INSERT_SQL, taskId, attemptId, fencingToken, claimGeneration, outputContent);
        return new PhysicalOutput(
                locator(taskId, attemptId, fencingToken, claimGeneration),
                sha256(contentBytes),
                contentBytes.length);
    }

    /**
     * 按四段身份读取原文。只执行 SELECT。
     * 无记录返回 present=false。多于一行时抛出异常，不挑选其中一行。
     * JDBC 异常原样抛出。
     */
    public OutputRead readOutputContent(
            String taskId,
            String attemptId,
            long fencingToken,
            long claimGeneration
    ) {
        validateIdentity(taskId, attemptId, fencingToken, claimGeneration);
        List<String> rows = jdbc.query(
                SELECT_SQL,
                (resultSet, rowNum) -> resultSet.getString("output_content"),
                taskId,
                attemptId,
                fencingToken,
                claimGeneration
        );
        if (rows.isEmpty()) {
            return OutputRead.notFound();
        }
        if (rows.size() != 1) {
            throw new AmbiguousOutputException();
        }
        return OutputRead.found(rows.get(0));
    }

    DataSource dataSource() {
        return dataSource;
    }

    private static void validateIdentity(
            String taskId,
            String attemptId,
            long fencingToken,
            long claimGeneration
    ) {
        // 路径段沿用 LocalWorkerOutputWriter 的安全字符集。斜杠、空格和其它字符会改变 locator 结构，直接拒绝。
        if (taskId == null || taskId.length() > MAX_IDENTITY_LENGTH || !SAFE_SEGMENT.matcher(taskId).matches()) {
            throw new IllegalArgumentException("taskId must be 1 to 128 safe characters");
        }
        if (attemptId == null || attemptId.length() > MAX_IDENTITY_LENGTH || !SAFE_SEGMENT.matcher(attemptId).matches()) {
            throw new IllegalArgumentException("attemptId must be 1 to 128 safe characters");
        }
        if (fencingToken < 1) {
            throw new IllegalArgumentException("fencingToken must be positive");
        }
        if (claimGeneration < 1) {
            throw new IllegalArgumentException("claimGeneration must be positive");
        }
    }

    private static String locator(String taskId, String attemptId, long fencingToken, long claimGeneration) {
        return LOCATOR_PREFIX + taskId + "/" + attemptId + "/" + fencingToken + "/" + claimGeneration;
    }

    private static String sha256(byte[] content) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }

    public record PhysicalOutput(String physicalLocator, String contentSha256, long contentSizeBytes) {
    }

    /**
     * 一次原文读取。present 为 false 时没有记录，outputContent 为空。
     * present 为 true 时 outputContent 是驱动返回的原始字符串。
     */
    public record OutputRead(boolean present, String outputContent) {
        public static OutputRead notFound() {
            return new OutputRead(false, null);
        }

        public static OutputRead found(String outputContent) {
            return new OutputRead(true, outputContent);
        }

        public OutputRead {
            if (!present && outputContent != null) {
                throw new IllegalArgumentException("absent Doris output cannot carry content");
            }
        }
    }

    public static final class AmbiguousOutputException extends IllegalStateException {
        public AmbiguousOutputException() {
            super("DORIS_OUTPUT_RESULT_AMBIGUOUS");
        }
    }
}
