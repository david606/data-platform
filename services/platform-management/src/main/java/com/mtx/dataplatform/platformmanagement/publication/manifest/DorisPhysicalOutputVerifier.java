package com.mtx.dataplatform.platformmanagement.publication.manifest;

import com.mtx.dataplatform.contracts.poc.OdsOrderPocRow;
import com.mtx.dataplatform.contracts.poc.OdsPaymentPocRow;
import com.mtx.dataplatform.contracts.poc.PocReadModel;
import com.mtx.dataplatform.contracts.poc.WorkerOutputContentContract;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

import javax.sql.DataSource;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * 使用 Platform Management 自己的 Doris 连接核验受控物理对象。
 * poc_events 保持旧版原文校验；ods_order_poc 校验真实列结构、单行身份及规范化行摘要。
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

    static final String ODS_SELECT_SQL = """
            SELECT task_id, attempt_id, fencing_token, claim_generation,
                   order_id, input_ref, input_version, input_content_type, raw_payload_sha256
            FROM data_platform_poc.ods_order_poc
            WHERE task_id = ?
              AND attempt_id = ?
              AND fencing_token = ?
              AND claim_generation = ?
            """;

    static final String ODS_DESCRIBE_SQL = "DESC data_platform_poc.ods_order_poc";

    static final String PAYMENT_SELECT_SQL = """
            SELECT task_id, attempt_id, fencing_token, claim_generation,
                   order_id, pay_type, amount, currency,
                   input_ref, input_version, input_content_type, raw_payload_sha256
            FROM data_platform_poc.ods_payment_poc
            WHERE task_id = ?
              AND attempt_id = ?
              AND fencing_token = ?
              AND claim_generation = ?
            """;

    static final String PAYMENT_DESCRIBE_SQL = "DESC data_platform_poc.ods_payment_poc";

    private static final String LEGACY_SCHEMA_FINGERPRINT_SOURCE = "worker-runtime-simulation-output/v1";
    private final JdbcTemplate jdbcTemplate;

    public DorisPhysicalOutputVerifier(DataSource dorisDataSource) {
        this(new JdbcTemplate(Objects.requireNonNull(dorisDataSource, "dorisDataSource")));
    }

    DorisPhysicalOutputVerifier(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = Objects.requireNonNull(jdbcTemplate, "jdbcTemplate");
    }

    @Override
    public VerificationResult verify(VerificationRequest request) {
        return verify(request, false);
    }

    @Override
    public VerificationResult verifyWorkerOutputV2(VerificationRequest request) {
        return verify(request, true);
    }

    private VerificationResult verify(VerificationRequest request, boolean workerOutputV2) {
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

        if (DorisPhysicalLocators.ODS_ORDER_TABLE.equals(location.table())) {
            if (workerOutputV2) {
                // Worker Output v2 规则只适用于 poc_events 的 worker-output；ODS 链路使用自己的规则集。
                return VerificationResult.mismatch(
                        "WORKER_OUTPUT_V2_LOCATOR_UNSUPPORTED", null, null, null, null, null);
            }
            return verifyOdsOrder(request, location);
        }
        if (DorisPhysicalLocators.ODS_PAYMENT_TABLE.equals(location.table())) {
            if (workerOutputV2) {
                return VerificationResult.mismatch(
                        "WORKER_OUTPUT_V2_LOCATOR_UNSUPPORTED", null, null, null, null, null);
            }
            return verifyOdsPayment(request, location);
        }
        return verifyLegacyOutput(request, location, workerOutputV2);
    }

    private VerificationResult verifyLegacyOutput(
            VerificationRequest request, DorisPhysicalLocators.ParsedLocator location, boolean workerOutputV2) {
        final List<String> rows;
        try {
            rows = jdbcTemplate.query(
                    SELECT_SQL,
                    (resultSet, rowNum) -> resultSet.getString("output_content"),
                    location.taskId(), location.attemptId(), location.fencingToken(), location.claimGeneration());
        } catch (DataAccessException exception) {
            return VerificationResult.indeterminate("DORIS_QUERY_FAILED");
        }
        if (rows.isEmpty()) return VerificationResult.notFound("DORIS_OBJECT_NOT_FOUND");
        if (rows.size() != 1 || rows.getFirst() == null) {
            return VerificationResult.indeterminate("DORIS_RESULT_AMBIGUOUS");
        }

        final byte[] content;
        if (workerOutputV2) {
            try {
                content = WorkerOutputContentContract.utf8Bytes(rows.getFirst());
            } catch (WorkerOutputContentContract.WorkerOutputContentException exception) {
                return VerificationResult.mismatch(exception.code(), null, null, null, null, null);
            }
        } else {
            content = rows.getFirst().getBytes(StandardCharsets.UTF_8);
        }
        String digest = sha256Hex(content);
        String objectVersion = "sha256:" + digest;
        long byteSize = content.length;
        OutputManifest.Member member = request.member();
        if (!member.physicalObjectVersion().equals(objectVersion)) {
            return VerificationResult.mismatch(
                    "PHYSICAL_OBJECT_VERSION_MISMATCH", objectVersion, null, digest, null, byteSize);
        }
        if (member.contentDigest() != null && !member.contentDigest().equalsIgnoreCase(digest)) {
            return VerificationResult.mismatch("CONTENT_DIGEST_MISMATCH", objectVersion, null, digest, null, byteSize);
        }
        if (member.byteSize() != null && member.byteSize() != byteSize) {
            return VerificationResult.mismatch("BYTE_SIZE_MISMATCH", objectVersion, null, digest, null, byteSize);
        }
        String schemaDigest = workerOutputV2
                ? PocReadModel.workerOutputSchemaDigestV2()
                : sha256Hex(LEGACY_SCHEMA_FINGERPRINT_SOURCE.getBytes(StandardCharsets.UTF_8));
        if (!schemaDigest.equalsIgnoreCase(member.schemaDigest())) {
            return VerificationResult.mismatch(
                    "SCHEMA_DIGEST_UNSUPPORTED_OR_MISMATCH", objectVersion, schemaDigest, digest, null, byteSize);
        }
        if (workerOutputV2) {
            return WorkerOutputV2Verification.verifyContent(
                    member, content, objectVersion, schemaDigest, digest, byteSize);
        }
        if (member.rowCount() != null) {
            return VerificationResult.indeterminate("ROW_COUNT_NOT_AVAILABLE_FOR_DORIS_ROW");
        }
        return VerificationResult.verified(objectVersion, schemaDigest, digest, null, byteSize);
    }

    private VerificationResult verifyOdsOrder(
            VerificationRequest request, DorisPhysicalLocators.ParsedLocator location) {
        OutputManifest.Member member = request.member();
        if (!OdsOrderPocRow.TABLE.equals(member.objectKey())
                || !OdsOrderPocRow.LOGICAL_OBJECT_ID.equals(member.logicalObjectId())
                || member.objectKind() != OutputManifest.ObjectKind.OBJECT
                || !"DORIS".equals(member.storageEngine())
                || !OdsOrderPocRow.STORAGE_PROFILE_ID.equals(member.storageProfileId())
                || member.physicalObjectVersion() == null || member.schemaDigest() == null
                || member.contentDigest() == null || member.rowCount() == null || member.byteSize() == null) {
            return VerificationResult.mismatch(
                    "DORIS_ODS_ORDER_MANIFEST_EVIDENCE_INVALID", null, null, null, null, null);
        }

        final List<ColumnSchema> actualSchema;
        final List<OdsOrderPocRow> rows;
        try {
            actualSchema = jdbcTemplate.query(ODS_DESCRIBE_SQL, (rs, rowNum) -> new ColumnSchema(
                    rs.getString("Field"),
                    normalizeType(rs.getString("Type")),
                    normalizeBoolean(rs.getString("Null")),
                    normalizeBoolean(rs.getString("Key"))));
            rows = jdbcTemplate.query(
                    ODS_SELECT_SQL, odsOrderRowMapper(),
                    location.taskId(), location.attemptId(), location.fencingToken(), location.claimGeneration());
        } catch (DataAccessException exception) {
            return VerificationResult.indeterminate("DORIS_ODS_ORDER_QUERY_FAILED");
        }

        if (!expectedSchema().equals(actualSchema)) {
            return VerificationResult.mismatch(
                    "DORIS_ODS_ORDER_SCHEMA_MISMATCH", null, schemaDigest(actualSchema), null, null, null);
        }
        if (rows.isEmpty()) return VerificationResult.notFound("DORIS_ODS_ORDER_NOT_FOUND");
        if (rows.size() != 1) {
            return VerificationResult.indeterminate("DORIS_ODS_ORDER_RESULT_AMBIGUOUS");
        }

        OdsOrderPocRow row = rows.getFirst();
        byte[] canonicalBytes = row.canonicalBytes();
        String digest = row.contentDigest();
        String objectVersion = "sha256:" + digest;
        long byteSize = canonicalBytes.length;
        if (!member.physicalObjectVersion().equals(objectVersion)) {
            return VerificationResult.mismatch(
                    "PHYSICAL_OBJECT_VERSION_MISMATCH", objectVersion, OdsOrderPocRow.schemaDigest(),
                    digest, 1L, byteSize);
        }
        if (member.contentDigest() == null || !member.contentDigest().equalsIgnoreCase(digest)) {
            return VerificationResult.mismatch(
                    "CONTENT_DIGEST_MISMATCH", objectVersion, OdsOrderPocRow.schemaDigest(),
                    digest, 1L, byteSize);
        }
        if (!OdsOrderPocRow.schemaDigest().equalsIgnoreCase(member.schemaDigest())) {
            return VerificationResult.mismatch(
                    "SCHEMA_DIGEST_MISMATCH", objectVersion, OdsOrderPocRow.schemaDigest(),
                    digest, 1L, byteSize);
        }
        if (member.rowCount() != null && member.rowCount() != 1L) {
            return VerificationResult.mismatch(
                    "ROW_COUNT_MISMATCH", objectVersion, OdsOrderPocRow.schemaDigest(),
                    digest, 1L, byteSize);
        }
        if (member.byteSize() != null && member.byteSize() != byteSize) {
            return VerificationResult.mismatch(
                    "BYTE_SIZE_MISMATCH", objectVersion, OdsOrderPocRow.schemaDigest(),
                    digest, 1L, byteSize);
        }
        return VerificationResult.verified(
                objectVersion, OdsOrderPocRow.schemaDigest(), digest, 1L, byteSize);
    }

    private static List<ColumnSchema> expectedSchema() {
        return List.of(
                new ColumnSchema("task_id", "VARCHAR(128)", false, true),
                new ColumnSchema("attempt_id", "VARCHAR(128)", false, true),
                new ColumnSchema("fencing_token", "BIGINT", false, true),
                new ColumnSchema("claim_generation", "BIGINT", false, true),
                new ColumnSchema("order_id", "VARCHAR(128)", false, false),
                new ColumnSchema("input_ref", "VARCHAR(512)", false, false),
                new ColumnSchema("input_version", "VARCHAR(256)", false, false),
                new ColumnSchema("input_content_type", "VARCHAR(128)", false, false),
                new ColumnSchema("raw_payload_sha256", "CHAR(64)", false, false));
    }

    /**
     * 核验 ODS 支付观察物理行。
     *
     * <p>规则与 {@link #verifyOdsOrder} 完全一致：先校验 Manifest 证据完整性，再核对物理表结构，
     * 最后要求恰好一行且规范化摘要、字节数、行数全部匹配。差异只在表、列集合和契约类型，
     * 因此复用同一段裁决逻辑，避免两条 ODS 链路出现不同口径。</p>
     */
    private VerificationResult verifyOdsPayment(
            VerificationRequest request, DorisPhysicalLocators.ParsedLocator location) {
        OutputManifest.Member member = request.member();
        if (!OdsPaymentPocRow.TABLE.equals(member.objectKey())
                || !OdsPaymentPocRow.LOGICAL_OBJECT_ID.equals(member.logicalObjectId())
                || member.objectKind() != OutputManifest.ObjectKind.OBJECT
                || !"DORIS".equals(member.storageEngine())
                || !OdsPaymentPocRow.STORAGE_PROFILE_ID.equals(member.storageProfileId())
                || member.physicalObjectVersion() == null || member.schemaDigest() == null
                || member.contentDigest() == null || member.rowCount() == null || member.byteSize() == null) {
            return VerificationResult.mismatch(
                    "DORIS_ODS_PAYMENT_MANIFEST_EVIDENCE_INVALID", null, null, null, null, null);
        }

        final List<ColumnSchema> actualSchema;
        final List<OdsPaymentPocRow> rows;
        try {
            actualSchema = jdbcTemplate.query(PAYMENT_DESCRIBE_SQL, (rs, rowNum) -> new ColumnSchema(
                    rs.getString("Field"),
                    normalizeType(rs.getString("Type")),
                    normalizeBoolean(rs.getString("Null")),
                    normalizeBoolean(rs.getString("Key"))));
            rows = jdbcTemplate.query(
                    PAYMENT_SELECT_SQL, paymentRowMapper(),
                    location.taskId(), location.attemptId(), location.fencingToken(), location.claimGeneration());
        } catch (DataAccessException exception) {
            return VerificationResult.indeterminate("DORIS_ODS_PAYMENT_QUERY_FAILED");
        }

        if (!expectedPaymentSchema().equals(actualSchema)) {
            return VerificationResult.mismatch(
                    "DORIS_ODS_PAYMENT_SCHEMA_MISMATCH", null, schemaDigest(actualSchema), null, null, null);
        }
        if (rows.isEmpty()) return VerificationResult.notFound("DORIS_ODS_PAYMENT_NOT_FOUND");
        if (rows.size() != 1) {
            return VerificationResult.indeterminate("DORIS_ODS_PAYMENT_RESULT_AMBIGUOUS");
        }

        OdsPaymentPocRow row = rows.getFirst();
        byte[] canonicalBytes = row.canonicalBytes();
        String digest = row.contentDigest();
        String objectVersion = "sha256:" + digest;
        long byteSize = canonicalBytes.length;
        if (!member.physicalObjectVersion().equals(objectVersion)) {
            return VerificationResult.mismatch(
                    "PHYSICAL_OBJECT_VERSION_MISMATCH", objectVersion, OdsPaymentPocRow.schemaDigest(),
                    digest, 1L, byteSize);
        }
        if (member.contentDigest() == null || !member.contentDigest().equalsIgnoreCase(digest)) {
            return VerificationResult.mismatch(
                    "CONTENT_DIGEST_MISMATCH", objectVersion, OdsPaymentPocRow.schemaDigest(),
                    digest, 1L, byteSize);
        }
        if (!OdsPaymentPocRow.schemaDigest().equalsIgnoreCase(member.schemaDigest())) {
            return VerificationResult.mismatch(
                    "SCHEMA_DIGEST_MISMATCH", objectVersion, OdsPaymentPocRow.schemaDigest(),
                    digest, 1L, byteSize);
        }
        if (member.rowCount() != null && member.rowCount() != 1L) {
            return VerificationResult.mismatch(
                    "ROW_COUNT_MISMATCH", objectVersion, OdsPaymentPocRow.schemaDigest(),
                    digest, 1L, byteSize);
        }
        if (member.byteSize() != null && member.byteSize() != byteSize) {
            return VerificationResult.mismatch(
                    "BYTE_SIZE_MISMATCH", objectVersion, OdsPaymentPocRow.schemaDigest(),
                    digest, 1L, byteSize);
        }
        return VerificationResult.verified(
                objectVersion, OdsPaymentPocRow.schemaDigest(), digest, 1L, byteSize);
    }

    private static List<ColumnSchema> expectedPaymentSchema() {
        return List.of(
                new ColumnSchema("task_id", "VARCHAR(128)", false, true),
                new ColumnSchema("attempt_id", "VARCHAR(128)", false, true),
                new ColumnSchema("fencing_token", "BIGINT", false, true),
                new ColumnSchema("claim_generation", "BIGINT", false, true),
                new ColumnSchema("order_id", "VARCHAR(128)", false, false),
                new ColumnSchema("pay_type", "VARCHAR(32)", false, false),
                new ColumnSchema("amount", "DECIMAL(18,2)", false, false),
                new ColumnSchema("currency", "CHAR(3)", false, false),
                new ColumnSchema("input_ref", "VARCHAR(512)", false, false),
                new ColumnSchema("input_version", "VARCHAR(256)", false, false),
                new ColumnSchema("input_content_type", "VARCHAR(128)", false, false),
                new ColumnSchema("raw_payload_sha256", "CHAR(64)", false, false));
    }

    private static String normalizeType(String type) {
        return type == null ? "" : type.replaceAll("\\s+", "").toUpperCase(Locale.ROOT);
    }

    private static boolean normalizeBoolean(String value) {
        return value != null && ("true".equalsIgnoreCase(value)
                || "yes".equalsIgnoreCase(value) || "1".equals(value));
    }

    private static String schemaDigest(List<ColumnSchema> schema) {
        String descriptor = String.join("\n", schema.stream()
                .map(column -> column.name() + "|" + column.type() + "|"
                        + (column.nullable() ? "NULL" : "NOT_NULL") + "|"
                        + (column.key() ? "KEY" : "VALUE"))
                .toList());
        return sha256Hex(descriptor.getBytes(StandardCharsets.UTF_8));
    }

    private static RowMapper<OdsOrderPocRow> odsOrderRowMapper() {
        return (rs, rowNum) -> new OdsOrderPocRow(
                rs.getString("task_id"),
                rs.getString("attempt_id"),
                rs.getLong("fencing_token"),
                rs.getLong("claim_generation"),
                rs.getString("order_id"),
                rs.getString("input_ref"),
                rs.getString("input_version"),
                rs.getString("input_content_type"),
                rs.getString("raw_payload_sha256"));
    }

    private static RowMapper<OdsPaymentPocRow> paymentRowMapper() {
        return (rs, rowNum) -> new OdsPaymentPocRow(
                rs.getString("task_id"),
                rs.getString("attempt_id"),
                rs.getLong("fencing_token"),
                rs.getLong("claim_generation"),
                rs.getString("order_id"),
                rs.getString("pay_type"),
                rs.getString("amount"),
                rs.getString("currency"),
                rs.getString("input_ref"),
                rs.getString("input_version"),
                rs.getString("input_content_type"),
                rs.getString("raw_payload_sha256"));
    }

    private record ColumnSchema(String name, String type, boolean nullable, boolean key) { }

    private static String sha256Hex(byte[] content) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }
}
