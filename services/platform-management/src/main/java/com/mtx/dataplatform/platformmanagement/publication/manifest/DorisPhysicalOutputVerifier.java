package com.mtx.dataplatform.platformmanagement.publication.manifest;

import com.mtx.dataplatform.contracts.example.DimMeituanOrderStatusRow;
import com.mtx.dataplatform.contracts.example.DwdMeituanOrderRow;
import com.mtx.dataplatform.contracts.example.DwsMeituanOrderStatusDailyRow;
import com.mtx.dataplatform.contracts.example.OdsMeituanOrderRow;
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

    static final String MEITUAN_ORDER_SELECT_SQL = """
            SELECT task_id, attempt_id, fencing_token, claim_generation,
                   callback_type, order_id, source_app_id, poi_code, poi_name,
                   raw_status, raw_pay_type,
                   total_amount_yuan, original_amount_yuan, shipping_fee_yuan,
                   online_payment_cent, poi_receive_cent, logistics_fee_cent, platform_service_fee_cent,
                   item_count, order_created_at, source_event_at, source_updated_at,
                   input_ref, input_version, input_content_type, raw_payload_sha256
            FROM data_platform_poc.ods_meituan_order
            WHERE task_id = ?
              AND attempt_id = ?
              AND fencing_token = ?
              AND claim_generation = ?
            """;

    static final String MEITUAN_ORDER_DESCRIBE_SQL = "DESC data_platform_poc.ods_meituan_order";

    /** DWD 美团订单表（E3-01）。 */
    static final String DWD_MEITUAN_ORDER_SELECT_SQL = """
            SELECT task_id, attempt_id, fencing_token, claim_generation,
                   order_id, source_app_id, poi_code, poi_name,
                   raw_status, order_status, status_mapping_evidence, raw_pay_type,
                   total_amount_yuan, original_amount_yuan, shipping_fee_yuan,
                   online_payment_cent, poi_receive_cent, logistics_fee_cent, platform_service_fee_cent,
                   item_count, order_created_at, source_event_at, source_updated_at,
                   source_task_id, source_attempt_id, source_raw_payload_sha256
            FROM data_platform_poc.dwd_meituan_order
            WHERE task_id = ?
              AND attempt_id = ?
              AND fencing_token = ?
              AND claim_generation = ?
            """;

    static final String DWD_MEITUAN_ORDER_DESCRIBE_SQL = "DESC data_platform_poc.dwd_meituan_order";

    /** DIM 美团订单状态维度表（E4-01）。 */
    static final String DIM_MEITUAN_ORDER_STATUS_SELECT_SQL = """
            SELECT task_id, attempt_id, fencing_token, claim_generation,
                   raw_status, order_status, status_mapping_evidence, status_description,
                   business_usable, spec_reference, mapping_rule_version,
                   source_task_id, source_attempt_id, source_raw_payload_sha256
            FROM data_platform_poc.dim_meituan_order_status
            WHERE task_id = ?
              AND attempt_id = ?
              AND fencing_token = ?
              AND claim_generation = ?
            """;

    static final String DIM_MEITUAN_ORDER_STATUS_DESCRIBE_SQL =
            "DESC data_platform_poc.dim_meituan_order_status";

    /** DWS 美团订单按日状态汇总表（E5-01-03）。 */
    static final String DWS_MEITUAN_ORDER_STATUS_DAILY_SELECT_SQL = """
            SELECT task_id, attempt_id, fencing_token, claim_generation,
                   stat_date, aggregate_rule_version,
                   dwd_row_count, order_count_total,
                   order_count_accepted, order_count_completed, order_count_cancelled,
                   order_count_unverified, order_count_unknown,
                   order_count_business_usable, order_count_not_business_usable,
                   latest_source_event_at, source_evidence_digest
            FROM data_platform_poc.dws_meituan_order_status_daily
            WHERE task_id = ?
              AND attempt_id = ?
              AND fencing_token = ?
              AND claim_generation = ?
            """;

    static final String DWS_MEITUAN_ORDER_STATUS_DAILY_DESCRIBE_SQL =
            "DESC data_platform_poc.dws_meituan_order_status_daily";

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
        if (DorisPhysicalLocators.ODS_MEITUAN_ORDER_TABLE.equals(location.table())) {
            if (workerOutputV2) {
                return VerificationResult.mismatch(
                        "WORKER_OUTPUT_V2_LOCATOR_UNSUPPORTED", null, null, null, null, null);
            }
            return verifyOdsMeituanOrder(request, location);
        }
        if (DorisPhysicalLocators.DWD_MEITUAN_ORDER_TABLE.equals(location.table())) {
            if (workerOutputV2) {
                return VerificationResult.mismatch(
                        "WORKER_OUTPUT_V2_LOCATOR_UNSUPPORTED", null, null, null, null, null);
            }
            return verifyDwdMeituanOrder(request, location);
        }
        if (DorisPhysicalLocators.DIM_MEITUAN_ORDER_STATUS_TABLE.equals(location.table())) {
            if (workerOutputV2) {
                return VerificationResult.mismatch(
                        "WORKER_OUTPUT_V2_LOCATOR_UNSUPPORTED", null, null, null, null, null);
            }
            return verifyDimMeituanOrderStatus(request, location);
        }
        if (DorisPhysicalLocators.DWS_MEITUAN_ORDER_STATUS_DAILY_TABLE.equals(location.table())) {
            if (workerOutputV2) {
                return VerificationResult.mismatch(
                        "WORKER_OUTPUT_V2_LOCATOR_UNSUPPORTED", null, null, null, null, null);
            }
            return verifyDwsMeituanOrderStatusDaily(request, location);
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

    /**
     * 核验美团订单 ODS 物理行。
     *
     * <p>裁决顺序与两条 POC ODS 链路完全一致：先校验 Manifest 证据完整性，再核对物理表结构，
     * 最后要求恰好一行且规范化摘要、字节数、行数全部匹配。差异只在表、列集合、契约类型，
     * 以及本表<b>含可空列</b>——可空列的 {@code NULL} 参与 {@code -1} 长度前缀编码，
     * 因此核验必须用同一个行对象的 {@code contentDigest()}，不能另写一套编码。</p>
     */
    private VerificationResult verifyOdsMeituanOrder(
            VerificationRequest request, DorisPhysicalLocators.ParsedLocator location) {
        OutputManifest.Member member = request.member();
        if (!OdsMeituanOrderRow.TABLE.equals(member.objectKey())
                || !OdsMeituanOrderRow.LOGICAL_OBJECT_ID.equals(member.logicalObjectId())
                || member.objectKind() != OutputManifest.ObjectKind.OBJECT
                || !"DORIS".equals(member.storageEngine())
                || !OdsMeituanOrderRow.STORAGE_PROFILE_ID.equals(member.storageProfileId())
                || member.physicalObjectVersion() == null || member.schemaDigest() == null
                || member.contentDigest() == null || member.rowCount() == null || member.byteSize() == null) {
            return VerificationResult.mismatch(
                    "DORIS_ODS_MEITUAN_ORDER_MANIFEST_EVIDENCE_INVALID", null, null, null, null, null);
        }

        final List<ColumnSchema> actualSchema;
        final List<OdsMeituanOrderRow> rows;
        try {
            actualSchema = jdbcTemplate.query(MEITUAN_ORDER_DESCRIBE_SQL, (rs, rowNum) -> new ColumnSchema(
                    rs.getString("Field"),
                    normalizeType(rs.getString("Type")),
                    normalizeBoolean(rs.getString("Null")),
                    normalizeBoolean(rs.getString("Key"))));
            rows = jdbcTemplate.query(
                    MEITUAN_ORDER_SELECT_SQL, meituanOrderRowMapper(),
                    location.taskId(), location.attemptId(), location.fencingToken(), location.claimGeneration());
        } catch (DataAccessException exception) {
            return VerificationResult.indeterminate("DORIS_ODS_MEITUAN_ORDER_QUERY_FAILED");
        }

        if (!expectedMeituanOrderSchema().equals(actualSchema)) {
            return VerificationResult.mismatch(
                    "DORIS_ODS_MEITUAN_ORDER_SCHEMA_MISMATCH", null, schemaDigest(actualSchema), null, null, null);
        }
        if (rows.isEmpty()) return VerificationResult.notFound("DORIS_ODS_MEITUAN_ORDER_NOT_FOUND");
        if (rows.size() != 1) {
            return VerificationResult.indeterminate("DORIS_ODS_MEITUAN_ORDER_RESULT_AMBIGUOUS");
        }

        OdsMeituanOrderRow row = rows.getFirst();
        byte[] canonicalBytes = row.canonicalBytes();
        String digest = row.contentDigest();
        String objectVersion = "sha256:" + digest;
        long byteSize = canonicalBytes.length;
        if (!member.physicalObjectVersion().equals(objectVersion)) {
            return VerificationResult.mismatch(
                    "PHYSICAL_OBJECT_VERSION_MISMATCH", objectVersion, OdsMeituanOrderRow.schemaDigest(),
                    digest, 1L, byteSize);
        }
        if (member.contentDigest() == null || !member.contentDigest().equalsIgnoreCase(digest)) {
            return VerificationResult.mismatch(
                    "CONTENT_DIGEST_MISMATCH", objectVersion, OdsMeituanOrderRow.schemaDigest(),
                    digest, 1L, byteSize);
        }
        if (!OdsMeituanOrderRow.schemaDigest().equalsIgnoreCase(member.schemaDigest())) {
            return VerificationResult.mismatch(
                    "SCHEMA_DIGEST_MISMATCH", objectVersion, OdsMeituanOrderRow.schemaDigest(),
                    digest, 1L, byteSize);
        }
        if (member.rowCount() != null && member.rowCount() != 1L) {
            return VerificationResult.mismatch(
                    "ROW_COUNT_MISMATCH", objectVersion, OdsMeituanOrderRow.schemaDigest(),
                    digest, 1L, byteSize);
        }
        if (member.byteSize() != null && member.byteSize() != byteSize) {
            return VerificationResult.mismatch(
                    "BYTE_SIZE_MISMATCH", objectVersion, OdsMeituanOrderRow.schemaDigest(),
                    digest, 1L, byteSize);
        }
        return VerificationResult.verified(
                objectVersion, OdsMeituanOrderRow.schemaDigest(), digest, 1L, byteSize);
    }

    /**
     * 校验 DWD 美团订单物理行（E3-01）。
     *
     * <p>与 {@link #verifyOdsMeituanOrder} 结构对称：Manifest 证据必须与物理行完全一致，
     * 包括 Schema Digest、Content Digest、字节数与行数。</p>
     */
    private VerificationResult verifyDwdMeituanOrder(
            VerificationRequest request, DorisPhysicalLocators.ParsedLocator location) {
        OutputManifest.Member member = request.member();
        if (!DwdMeituanOrderRow.TABLE.equals(member.objectKey())
                || !DwdMeituanOrderRow.LOGICAL_OBJECT_ID.equals(member.logicalObjectId())
                || member.objectKind() != OutputManifest.ObjectKind.OBJECT
                || !"DORIS".equals(member.storageEngine())
                || !DwdMeituanOrderRow.STORAGE_PROFILE_ID.equals(member.storageProfileId())
                || member.physicalObjectVersion() == null || member.schemaDigest() == null
                || member.contentDigest() == null || member.rowCount() == null || member.byteSize() == null) {
            return VerificationResult.mismatch(
                    "DORIS_DWD_MEITUAN_ORDER_MANIFEST_EVIDENCE_INVALID", null, null, null, null, null);
        }

        final List<ColumnSchema> actualSchema;
        final List<DwdMeituanOrderRow> rows;
        try {
            actualSchema = jdbcTemplate.query(DWD_MEITUAN_ORDER_DESCRIBE_SQL, (rs, rowNum) -> new ColumnSchema(
                    rs.getString("Field"),
                    normalizeType(rs.getString("Type")),
                    normalizeBoolean(rs.getString("Null")),
                    normalizeBoolean(rs.getString("Key"))));
            rows = jdbcTemplate.query(
                    DWD_MEITUAN_ORDER_SELECT_SQL, dwdMeituanOrderRowMapper(),
                    location.taskId(), location.attemptId(), location.fencingToken(), location.claimGeneration());
        } catch (DataAccessException exception) {
            return VerificationResult.indeterminate("DORIS_DWD_MEITUAN_ORDER_QUERY_FAILED");
        }

        if (!expectedDwdMeituanOrderSchema().equals(actualSchema)) {
            return VerificationResult.mismatch(
                    "DORIS_DWD_MEITUAN_ORDER_SCHEMA_MISMATCH", null, schemaDigest(actualSchema), null, null, null);
        }
        if (rows.isEmpty()) return VerificationResult.notFound("DORIS_DWD_MEITUAN_ORDER_NOT_FOUND");
        if (rows.size() != 1) {
            return VerificationResult.indeterminate("DORIS_DWD_MEITUAN_ORDER_RESULT_AMBIGUOUS");
        }

        DwdMeituanOrderRow row = rows.getFirst();
        byte[] canonicalBytes = row.canonicalBytes();
        String digest = row.contentDigest();
        String objectVersion = "sha256:" + digest;
        long byteSize = canonicalBytes.length;
        if (!member.physicalObjectVersion().equals(objectVersion)) {
            return VerificationResult.mismatch(
                    "PHYSICAL_OBJECT_VERSION_MISMATCH", objectVersion, DwdMeituanOrderRow.schemaDigest(),
                    digest, 1L, byteSize);
        }
        if (member.contentDigest() == null || !member.contentDigest().equalsIgnoreCase(digest)) {
            return VerificationResult.mismatch(
                    "CONTENT_DIGEST_MISMATCH", objectVersion, DwdMeituanOrderRow.schemaDigest(),
                    digest, 1L, byteSize);
        }
        if (!DwdMeituanOrderRow.schemaDigest().equalsIgnoreCase(member.schemaDigest())) {
            return VerificationResult.mismatch(
                    "SCHEMA_DIGEST_MISMATCH", objectVersion, DwdMeituanOrderRow.schemaDigest(),
                    digest, 1L, byteSize);
        }
        if (member.rowCount() != null && member.rowCount() != 1L) {
            return VerificationResult.mismatch(
                    "ROW_COUNT_MISMATCH", objectVersion, DwdMeituanOrderRow.schemaDigest(),
                    digest, 1L, byteSize);
        }
        if (member.byteSize() != null && member.byteSize() != byteSize) {
            return VerificationResult.mismatch(
                    "BYTE_SIZE_MISMATCH", objectVersion, DwdMeituanOrderRow.schemaDigest(),
                    digest, 1L, byteSize);
        }
        return VerificationResult.verified(
                objectVersion, DwdMeituanOrderRow.schemaDigest(), digest, 1L, byteSize);
    }

    /**
     * 校验 DIM 美团订单状态维度物理行（E4-01）。
     *
     * <p>与 {@link #verifyDwdMeituanOrder} 结构对称：Manifest 证据必须与物理行完全一致，
     * 包括 Schema Digest、Content Digest、字节数与行数。本表无空值列，因此
     * {@code business_usable} 用 {@code getBoolean} 读回，与规范化字节的 {@code "true"}/{@code "false"} 一致。</p>
     */
    private VerificationResult verifyDimMeituanOrderStatus(
            VerificationRequest request, DorisPhysicalLocators.ParsedLocator location) {
        OutputManifest.Member member = request.member();
        if (!DimMeituanOrderStatusRow.TABLE.equals(member.objectKey())
                || !DimMeituanOrderStatusRow.LOGICAL_OBJECT_ID.equals(member.logicalObjectId())
                || member.objectKind() != OutputManifest.ObjectKind.OBJECT
                || !"DORIS".equals(member.storageEngine())
                || !DimMeituanOrderStatusRow.STORAGE_PROFILE_ID.equals(member.storageProfileId())
                || member.physicalObjectVersion() == null || member.schemaDigest() == null
                || member.contentDigest() == null || member.rowCount() == null || member.byteSize() == null) {
            return VerificationResult.mismatch(
                    "DORIS_DIM_MEITUAN_ORDER_STATUS_MANIFEST_EVIDENCE_INVALID",
                    null, null, null, null, null);
        }

        final List<ColumnSchema> actualSchema;
        final List<DimMeituanOrderStatusRow> rows;
        try {
            actualSchema = jdbcTemplate.query(
                    DIM_MEITUAN_ORDER_STATUS_DESCRIBE_SQL, (rs, rowNum) -> new ColumnSchema(
                            rs.getString("Field"),
                            normalizeType(rs.getString("Type")),
                            normalizeBoolean(rs.getString("Null")),
                            normalizeBoolean(rs.getString("Key"))));
            rows = jdbcTemplate.query(
                    DIM_MEITUAN_ORDER_STATUS_SELECT_SQL, dimMeituanOrderStatusRowMapper(),
                    location.taskId(), location.attemptId(), location.fencingToken(), location.claimGeneration());
        } catch (DataAccessException exception) {
            return VerificationResult.indeterminate("DORIS_DIM_MEITUAN_ORDER_STATUS_QUERY_FAILED");
        }

        if (!expectedDimMeituanOrderStatusSchema().equals(actualSchema)) {
            return VerificationResult.mismatch(
                    "DORIS_DIM_MEITUAN_ORDER_STATUS_SCHEMA_MISMATCH",
                    null, schemaDigest(actualSchema), null, null, null);
        }
        if (rows.isEmpty()) return VerificationResult.notFound("DORIS_DIM_MEITUAN_ORDER_STATUS_NOT_FOUND");
        if (rows.size() != 1) {
            return VerificationResult.indeterminate("DORIS_DIM_MEITUAN_ORDER_STATUS_RESULT_AMBIGUOUS");
        }

        DimMeituanOrderStatusRow row = rows.getFirst();
        byte[] canonicalBytes = row.canonicalBytes();
        String digest = row.contentDigest();
        String objectVersion = "sha256:" + digest;
        long byteSize = canonicalBytes.length;
        if (!member.physicalObjectVersion().equals(objectVersion)) {
            return VerificationResult.mismatch(
                    "PHYSICAL_OBJECT_VERSION_MISMATCH", objectVersion,
                    DimMeituanOrderStatusRow.schemaDigest(), digest, 1L, byteSize);
        }
        if (member.contentDigest() == null || !member.contentDigest().equalsIgnoreCase(digest)) {
            return VerificationResult.mismatch(
                    "CONTENT_DIGEST_MISMATCH", objectVersion,
                    DimMeituanOrderStatusRow.schemaDigest(), digest, 1L, byteSize);
        }
        if (!DimMeituanOrderStatusRow.schemaDigest().equalsIgnoreCase(member.schemaDigest())) {
            return VerificationResult.mismatch(
                    "SCHEMA_DIGEST_MISMATCH", objectVersion,
                    DimMeituanOrderStatusRow.schemaDigest(), digest, 1L, byteSize);
        }
        if (member.rowCount() != null && member.rowCount() != 1L) {
            return VerificationResult.mismatch(
                    "ROW_COUNT_MISMATCH", objectVersion,
                    DimMeituanOrderStatusRow.schemaDigest(), digest, 1L, byteSize);
        }
        if (member.byteSize() != null && member.byteSize() != byteSize) {
            return VerificationResult.mismatch(
                    "BYTE_SIZE_MISMATCH", objectVersion,
                    DimMeituanOrderStatusRow.schemaDigest(), digest, 1L, byteSize);
        }
        return VerificationResult.verified(
                objectVersion, DimMeituanOrderStatusRow.schemaDigest(), digest, 1L, byteSize);
    }

    /**
     * 校验 DWS 美团订单按日状态汇总物理行（E5-01-03）。
     *
     * <p><b>这是第 6 次按表复制（E5-01-02 Q5 已批准，刻意不抽象）</b>。
     * 裁决序列与 {@link #verifyDimMeituanOrderStatus} 完全一致：Manifest 证据完整性 →
     * {@code DESC} 结构比对 → 恰好一行 → {@code physicalObjectVersion} / {@code contentDigest} /
     * {@code schemaDigest} / {@code rowCount} / {@code byteSize} 五连校验。</p>
     *
     * <p>为什么不抽象：{@code DorisPhysicalOutputVerifier} 与 {@code DorisPhysicalLocators}
     * 是<b>已验收数据的唯一物理裁决点</b>。改造它会使既有 6 张表的核验口径同时变动，
     * 风险远高于一次机械复制。复制不引入判断力，结构不符会立刻以 {@code SCHEMA_MISMATCH} 暴露。
     * 抽象触发条件已预先声明：出现第 7 张按表核验的表，或出现第二处需要同步修改
     * Row / Locators / Verifier 三处的需求。</p>
     *
     * <p>本表零可空列，因此 9 个计数列用 {@code getLong} 读回是安全的，
     * 不需要 {@code getObject(..., Long.class)}。</p>
     */
    private VerificationResult verifyDwsMeituanOrderStatusDaily(
            VerificationRequest request, DorisPhysicalLocators.ParsedLocator location) {
        OutputManifest.Member member = request.member();
        if (!DwsMeituanOrderStatusDailyRow.TABLE.equals(member.objectKey())
                || !DwsMeituanOrderStatusDailyRow.LOGICAL_OBJECT_ID.equals(member.logicalObjectId())
                || member.objectKind() != OutputManifest.ObjectKind.OBJECT
                || !"DORIS".equals(member.storageEngine())
                || !DwsMeituanOrderStatusDailyRow.STORAGE_PROFILE_ID.equals(member.storageProfileId())
                || member.physicalObjectVersion() == null || member.schemaDigest() == null
                || member.contentDigest() == null || member.rowCount() == null || member.byteSize() == null) {
            return VerificationResult.mismatch(
                    "DORIS_DWS_MEITUAN_ORDER_STATUS_DAILY_MANIFEST_EVIDENCE_INVALID",
                    null, null, null, null, null);
        }

        final List<ColumnSchema> actualSchema;
        final List<DwsMeituanOrderStatusDailyRow> rows;
        try {
            actualSchema = jdbcTemplate.query(
                    DWS_MEITUAN_ORDER_STATUS_DAILY_DESCRIBE_SQL, (rs, rowNum) -> new ColumnSchema(
                            rs.getString("Field"),
                            normalizeType(rs.getString("Type")),
                            normalizeBoolean(rs.getString("Null")),
                            normalizeBoolean(rs.getString("Key"))));
            rows = jdbcTemplate.query(
                    DWS_MEITUAN_ORDER_STATUS_DAILY_SELECT_SQL, dwsMeituanOrderStatusDailyRowMapper(),
                    location.taskId(), location.attemptId(), location.fencingToken(), location.claimGeneration());
        } catch (DataAccessException exception) {
            return VerificationResult.indeterminate(
                    "DORIS_DWS_MEITUAN_ORDER_STATUS_DAILY_QUERY_FAILED");
        }

        if (!expectedDwsMeituanOrderStatusDailySchema().equals(actualSchema)) {
            return VerificationResult.mismatch(
                    "DORIS_DWS_MEITUAN_ORDER_STATUS_DAILY_SCHEMA_MISMATCH",
                    null, schemaDigest(actualSchema), null, null, null);
        }
        if (rows.isEmpty()) {
            return VerificationResult.notFound("DORIS_DWS_MEITUAN_ORDER_STATUS_DAILY_NOT_FOUND");
        }
        if (rows.size() != 1) {
            return VerificationResult.indeterminate(
                    "DORIS_DWS_MEITUAN_ORDER_STATUS_DAILY_RESULT_AMBIGUOUS");
        }

        DwsMeituanOrderStatusDailyRow row = rows.getFirst();
        byte[] canonicalBytes = row.canonicalBytes();
        String digest = row.contentDigest();
        String objectVersion = "sha256:" + digest;
        long byteSize = canonicalBytes.length;
        if (!member.physicalObjectVersion().equals(objectVersion)) {
            return VerificationResult.mismatch(
                    "PHYSICAL_OBJECT_VERSION_MISMATCH", objectVersion,
                    DwsMeituanOrderStatusDailyRow.schemaDigest(), digest, 1L, byteSize);
        }
        if (member.contentDigest() == null || !member.contentDigest().equalsIgnoreCase(digest)) {
            return VerificationResult.mismatch(
                    "CONTENT_DIGEST_MISMATCH", objectVersion,
                    DwsMeituanOrderStatusDailyRow.schemaDigest(), digest, 1L, byteSize);
        }
        if (!DwsMeituanOrderStatusDailyRow.schemaDigest().equalsIgnoreCase(member.schemaDigest())) {
            return VerificationResult.mismatch(
                    "SCHEMA_DIGEST_MISMATCH", objectVersion,
                    DwsMeituanOrderStatusDailyRow.schemaDigest(), digest, 1L, byteSize);
        }
        if (member.rowCount() != null && member.rowCount() != 1L) {
            return VerificationResult.mismatch(
                    "ROW_COUNT_MISMATCH", objectVersion,
                    DwsMeituanOrderStatusDailyRow.schemaDigest(), digest, 1L, byteSize);
        }
        if (member.byteSize() != null && member.byteSize() != byteSize) {
            return VerificationResult.mismatch(
                    "BYTE_SIZE_MISMATCH", objectVersion,
                    DwsMeituanOrderStatusDailyRow.schemaDigest(), digest, 1L, byteSize);
        }
        return VerificationResult.verified(
                objectVersion, DwsMeituanOrderStatusDailyRow.schemaDigest(), digest, 1L, byteSize);
    }

    /** DWS 美团订单按日状态汇总表的期望结构（17 列，全部 NOT NULL）。 */
    private static List<ColumnSchema> expectedDwsMeituanOrderStatusDailySchema() {
        return List.of(
                new ColumnSchema("task_id", "VARCHAR(128)", false, true),
                new ColumnSchema("attempt_id", "VARCHAR(128)", false, true),
                new ColumnSchema("fencing_token", "BIGINT", false, true),
                new ColumnSchema("claim_generation", "BIGINT", false, true),
                new ColumnSchema("stat_date", "VARCHAR(10)", false, false),
                new ColumnSchema("aggregate_rule_version", "VARCHAR(64)", false, false),
                new ColumnSchema("dwd_row_count", "BIGINT", false, false),
                new ColumnSchema("order_count_total", "BIGINT", false, false),
                new ColumnSchema("order_count_accepted", "BIGINT", false, false),
                new ColumnSchema("order_count_completed", "BIGINT", false, false),
                new ColumnSchema("order_count_cancelled", "BIGINT", false, false),
                new ColumnSchema("order_count_unverified", "BIGINT", false, false),
                new ColumnSchema("order_count_unknown", "BIGINT", false, false),
                new ColumnSchema("order_count_business_usable", "BIGINT", false, false),
                new ColumnSchema("order_count_not_business_usable", "BIGINT", false, false),
                new ColumnSchema("latest_source_event_at", "VARCHAR(32)", false, false),
                new ColumnSchema("source_evidence_digest", "CHAR(64)", false, false));
    }

    private static RowMapper<DwsMeituanOrderStatusDailyRow> dwsMeituanOrderStatusDailyRowMapper() {
        return (rs, rowNum) -> new DwsMeituanOrderStatusDailyRow(
                rs.getString("task_id"),
                rs.getString("attempt_id"),
                rs.getLong("fencing_token"),
                rs.getLong("claim_generation"),
                rs.getString("stat_date"),
                rs.getString("aggregate_rule_version"),
                rs.getLong("dwd_row_count"),
                rs.getLong("order_count_total"),
                rs.getLong("order_count_accepted"),
                rs.getLong("order_count_completed"),
                rs.getLong("order_count_cancelled"),
                rs.getLong("order_count_unverified"),
                rs.getLong("order_count_unknown"),
                rs.getLong("order_count_business_usable"),
                rs.getLong("order_count_not_business_usable"),
                rs.getString("latest_source_event_at"),
                rs.getString("source_evidence_digest"));
    }

    /** DIM 美团订单状态维度表的期望结构。 */
    private static List<ColumnSchema> expectedDimMeituanOrderStatusSchema() {
        return List.of(
                new ColumnSchema("task_id", "VARCHAR(128)", false, true),
                new ColumnSchema("attempt_id", "VARCHAR(128)", false, true),
                new ColumnSchema("fencing_token", "BIGINT", false, true),
                new ColumnSchema("claim_generation", "BIGINT", false, true),
                new ColumnSchema("raw_status", "VARCHAR(16)", false, false),
                new ColumnSchema("order_status", "VARCHAR(32)", false, false),
                new ColumnSchema("status_mapping_evidence", "VARCHAR(32)", false, false),
                new ColumnSchema("status_description", "VARCHAR(512)", false, false),
                new ColumnSchema("business_usable", "BOOLEAN", false, false),
                new ColumnSchema("spec_reference", "VARCHAR(128)", false, false),
                new ColumnSchema("mapping_rule_version", "VARCHAR(64)", false, false),
                new ColumnSchema("source_task_id", "VARCHAR(128)", false, false),
                new ColumnSchema("source_attempt_id", "VARCHAR(128)", false, false),
                new ColumnSchema("source_raw_payload_sha256", "CHAR(64)", false, false));
    }

    private static RowMapper<DimMeituanOrderStatusRow> dimMeituanOrderStatusRowMapper() {
        return (rs, rowNum) -> new DimMeituanOrderStatusRow(
                rs.getString("task_id"),
                rs.getString("attempt_id"),
                rs.getLong("fencing_token"),
                rs.getLong("claim_generation"),
                rs.getString("raw_status"),
                rs.getString("order_status"),
                rs.getString("status_mapping_evidence"),
                rs.getString("status_description"),
                rs.getBoolean("business_usable"),
                rs.getString("spec_reference"),
                rs.getString("mapping_rule_version"),
                rs.getString("source_task_id"),
                rs.getString("source_attempt_id"),
                rs.getString("source_raw_payload_sha256"));
    }

    /** DWD 美团订单表的期望结构。 */
    private static List<ColumnSchema> expectedDwdMeituanOrderSchema() {
        return List.of(
                new ColumnSchema("task_id", "VARCHAR(128)", false, true),
                new ColumnSchema("attempt_id", "VARCHAR(128)", false, true),
                new ColumnSchema("fencing_token", "BIGINT", false, true),
                new ColumnSchema("claim_generation", "BIGINT", false, true),
                new ColumnSchema("order_id", "VARCHAR(128)", false, false),
                new ColumnSchema("source_app_id", "VARCHAR(64)", false, false),
                new ColumnSchema("poi_code", "VARCHAR(64)", false, false),
                new ColumnSchema("poi_name", "VARCHAR(256)", true, false),
                new ColumnSchema("raw_status", "VARCHAR(16)", false, false),
                new ColumnSchema("order_status", "VARCHAR(32)", false, false),
                new ColumnSchema("status_mapping_evidence", "VARCHAR(32)", false, false),
                new ColumnSchema("raw_pay_type", "VARCHAR(16)", false, false),
                new ColumnSchema("total_amount_yuan", "DECIMAL(18,2)", false, false),
                new ColumnSchema("original_amount_yuan", "DECIMAL(18,2)", false, false),
                new ColumnSchema("shipping_fee_yuan", "DECIMAL(18,2)", false, false),
                new ColumnSchema("online_payment_cent", "BIGINT", true, false),
                new ColumnSchema("poi_receive_cent", "BIGINT", true, false),
                new ColumnSchema("logistics_fee_cent", "BIGINT", true, false),
                new ColumnSchema("platform_service_fee_cent", "BIGINT", true, false),
                new ColumnSchema("item_count", "INT", false, false),
                new ColumnSchema("order_created_at", "VARCHAR(32)", false, false),
                new ColumnSchema("source_event_at", "VARCHAR(32)", false, false),
                new ColumnSchema("source_updated_at", "VARCHAR(32)", true, false),
                new ColumnSchema("source_task_id", "VARCHAR(128)", false, false),
                new ColumnSchema("source_attempt_id", "VARCHAR(128)", false, false),
                new ColumnSchema("source_raw_payload_sha256", "CHAR(64)", false, false));
    }

    private static RowMapper<DwdMeituanOrderRow> dwdMeituanOrderRowMapper() {
        return (rs, rowNum) -> new DwdMeituanOrderRow(
                rs.getString("task_id"),
                rs.getString("attempt_id"),
                rs.getLong("fencing_token"),
                rs.getLong("claim_generation"),
                rs.getString("order_id"),
                rs.getString("source_app_id"),
                rs.getString("poi_code"),
                rs.getString("poi_name"),
                rs.getString("raw_status"),
                rs.getString("order_status"),
                rs.getString("status_mapping_evidence"),
                rs.getString("raw_pay_type"),
                rs.getString("total_amount_yuan"),
                rs.getString("original_amount_yuan"),
                rs.getString("shipping_fee_yuan"),
                // 可空列：getObject 保留 NULL，getLong 会把 NULL 读成 0。
                rs.getObject("online_payment_cent", Long.class),
                rs.getObject("poi_receive_cent", Long.class),
                rs.getObject("logistics_fee_cent", Long.class),
                rs.getObject("platform_service_fee_cent", Long.class),
                rs.getInt("item_count"),
                rs.getString("order_created_at"),
                rs.getString("source_event_at"),
                rs.getString("source_updated_at"),
                rs.getString("source_task_id"),
                rs.getString("source_attempt_id"),
                rs.getString("source_raw_payload_sha256"));
    }

    /**
     * 美团订单表的期望结构。
     *
     * <p>{@code nullable} 必须与 {@code OdsMeituanOrderRow.SCHEMA} 的 {@code NULL} 声明和 DDL 一致；
     * 任何一处不一致都会让 {@code DESC} 核验失败，这是刻意的失败关闭。</p>
     */
    private static List<ColumnSchema> expectedMeituanOrderSchema() {
        return List.of(
                new ColumnSchema("task_id", "VARCHAR(128)", false, true),
                new ColumnSchema("attempt_id", "VARCHAR(128)", false, true),
                new ColumnSchema("fencing_token", "BIGINT", false, true),
                new ColumnSchema("claim_generation", "BIGINT", false, true),
                new ColumnSchema("callback_type", "VARCHAR(16)", false, false),
                new ColumnSchema("order_id", "VARCHAR(128)", false, false),
                new ColumnSchema("source_app_id", "VARCHAR(64)", false, false),
                new ColumnSchema("poi_code", "VARCHAR(64)", false, false),
                new ColumnSchema("poi_name", "VARCHAR(256)", true, false),
                new ColumnSchema("raw_status", "VARCHAR(16)", false, false),
                new ColumnSchema("raw_pay_type", "VARCHAR(16)", false, false),
                new ColumnSchema("total_amount_yuan", "DECIMAL(18,2)", false, false),
                new ColumnSchema("original_amount_yuan", "DECIMAL(18,2)", false, false),
                new ColumnSchema("shipping_fee_yuan", "DECIMAL(18,2)", false, false),
                new ColumnSchema("online_payment_cent", "BIGINT", true, false),
                new ColumnSchema("poi_receive_cent", "BIGINT", true, false),
                new ColumnSchema("logistics_fee_cent", "BIGINT", true, false),
                new ColumnSchema("platform_service_fee_cent", "BIGINT", true, false),
                new ColumnSchema("item_count", "INT", false, false),
                new ColumnSchema("order_created_at", "VARCHAR(32)", false, false),
                new ColumnSchema("source_event_at", "VARCHAR(32)", false, false),
                new ColumnSchema("source_updated_at", "VARCHAR(32)", true, false),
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

    private static RowMapper<OdsPaymentPocRow> paymentRowMapper() {        return (rs, rowNum) -> new OdsPaymentPocRow(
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

    private static RowMapper<OdsMeituanOrderRow> meituanOrderRowMapper() {
        return (rs, rowNum) -> new OdsMeituanOrderRow(
                rs.getString("task_id"),
                rs.getString("attempt_id"),
                rs.getLong("fencing_token"),
                rs.getLong("claim_generation"),
                rs.getString("callback_type"),
                rs.getString("order_id"),
                rs.getString("source_app_id"),
                rs.getString("poi_code"),
                rs.getString("poi_name"),
                rs.getString("raw_status"),
                rs.getString("raw_pay_type"),
                rs.getString("total_amount_yuan"),
                rs.getString("original_amount_yuan"),
                rs.getString("shipping_fee_yuan"),
                // 可空列必须用 getObject：getLong 会把 NULL 读成 0，等于伪造金额。
                rs.getObject("online_payment_cent", Long.class),
                rs.getObject("poi_receive_cent", Long.class),
                rs.getObject("logistics_fee_cent", Long.class),
                rs.getObject("platform_service_fee_cent", Long.class),
                rs.getInt("item_count"),
                rs.getString("order_created_at"),
                rs.getString("source_event_at"),
                rs.getString("source_updated_at"),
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
