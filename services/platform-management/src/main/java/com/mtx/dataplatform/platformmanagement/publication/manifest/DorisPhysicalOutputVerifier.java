package com.mtx.dataplatform.platformmanagement.publication.manifest;

import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

import javax.sql.DataSource;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;

/**
 * 用 Platform Management 自己的 Doris 连接核对 poc_events 中的一条原始输出。
 * 查询使用 task、attempt、fencing token、claim generation 四段身份。
 * 表上没有 schema 和 row count；schema 只与既有模拟输出指纹比较，声明了 rowCount 时不能给出 VERIFIED。
 * 查询不加入 MySQL 事务，失败时返回 INDETERMINATE，也不改查本地文件。
 */
public final class DorisPhysicalOutputVerifier implements PhysicalOutputVerifier {

    static final String SELECT_SQL = """
            SELECT output_content
            FROM data_platform_poc.poc_events
            WHERE task_id = ?
              AND attempt_id = ?
              AND fencing_token = ?
              AND claim_generation = ?
            """;

    /**
     * 与 LocalFile verifier 相同的不透明输出约定。poc_events 不保存这个值。
     */
    private static final String SCHEMA_FINGERPRINT_SOURCE = "worker-runtime-simulation-output/v1";

    private final JdbcTemplate jdbcTemplate;

    public DorisPhysicalOutputVerifier(DataSource dorisDataSource) {
        this(new JdbcTemplate(Objects.requireNonNull(dorisDataSource, "dorisDataSource")));
    }

    DorisPhysicalOutputVerifier(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = Objects.requireNonNull(jdbcTemplate, "jdbcTemplate");
    }

    @Override
    public VerificationResult verify(VerificationRequest request) {
        Objects.requireNonNull(request, "request must not be null");
        final DorisPhysicalLocators.ParsedLocator location;
        try {
            location = DorisPhysicalLocators.parse(request.member().physicalLocator());
        } catch (RuntimeException exception) {
            return VerificationResult.mismatch("PHYSICAL_LOCATOR_INVALID", null, null, null, null, null);
        }
        if (!request.taskId().equals(location.taskId())
                || !request.attemptId().equals(location.attemptId())
                || request.fencingToken() != location.fencingToken()
                || !Objects.equals(request.claimGeneration(), location.claimGeneration())) {
            return VerificationResult.mismatch("EXECUTION_IDENTITY_MISMATCH", null, null, null, null, null);
        }

        final List<String> rows;
        try {
            rows = jdbcTemplate.query(
                    SELECT_SQL,
                    contentMapper(),
                    location.taskId(),
                    location.attemptId(),
                    location.fencingToken(),
                    location.claimGeneration()
            );
        } catch (DataAccessException exception) {
            return VerificationResult.indeterminate("DORIS_QUERY_FAILED");
        }
        if (rows.isEmpty()) {
            return VerificationResult.notFound("DORIS_OBJECT_NOT_FOUND");
        }
        if (rows.size() != 1 || rows.getFirst() == null) {
            return VerificationResult.indeterminate("DORIS_RESULT_AMBIGUOUS");
        }

        // 使用驱动返回的字符串原值。不解析 JSON，也不改用别的字符集。
        byte[] content = rows.getFirst().getBytes(StandardCharsets.UTF_8);
        String contentDigest = sha256Hex(content);
        String objectVersion = "sha256:" + contentDigest;
        long byteSize = content.length;
        OutputManifest.Member member = request.member();
        if (!member.physicalObjectVersion().equals(objectVersion)) {
            return VerificationResult.mismatch(
                    "PHYSICAL_OBJECT_VERSION_MISMATCH", objectVersion, null, contentDigest, null, byteSize
            );
        }
        if (member.contentDigest() != null && !member.contentDigest().equalsIgnoreCase(contentDigest)) {
            return VerificationResult.mismatch(
                    "CONTENT_DIGEST_MISMATCH", objectVersion, null, contentDigest, null, byteSize
            );
        }
        if (member.byteSize() != null && member.byteSize() != byteSize) {
            return VerificationResult.mismatch(
                    "BYTE_SIZE_MISMATCH", objectVersion, null, contentDigest, null, byteSize
            );
        }

        String schemaDigest = sha256Hex(SCHEMA_FINGERPRINT_SOURCE.getBytes(StandardCharsets.UTF_8));
        if (!schemaDigest.equalsIgnoreCase(member.schemaDigest())) {
            return VerificationResult.mismatch(
                    "SCHEMA_DIGEST_UNSUPPORTED_OR_MISMATCH", objectVersion,
                    schemaDigest, contentDigest, null, byteSize
            );
        }
        if (member.rowCount() != null) {
            return VerificationResult.indeterminate("ROW_COUNT_NOT_AVAILABLE_FOR_DORIS_ROW");
        }
        return VerificationResult.verified(objectVersion, schemaDigest, contentDigest, null, byteSize);
    }

    private static RowMapper<String> contentMapper() {
        return (resultSet, rowNum) -> resultSet.getString("output_content");
    }

    private static String sha256Hex(byte[] content) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }
}
