package com.mtx.dataplatform.platformmanagement.publication.manifest;

import com.mtx.dataplatform.contracts.poc.PocReadModel;
import com.mtx.dataplatform.contracts.poc.WorkerOutputContentContract;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;

import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * {@code poc_events} 的旧版原文核验（平台通用）。
 *
 * <p><b>为什么算平台通用而非业务专属</b>：本插件只按 Claim 四元组读取一列 {@code output_content}
 * 并比对字节级证据，不含任何渠道名、业务字段名或业务状态码。
 * 它同时承载 {@code worker-output-v2} 的严格 UTF-8 / JSON rows 校验。</p>
 *
 * <p><b>行为必须与抽取前逐字节一致</b>，包括：行数不为 1 时返回 {@code DORIS_RESULT_AMBIGUOUS}；
 * 非 v2 路径下声明了 {@code rowCount} 返回 {@code ROW_COUNT_NOT_AVAILABLE_FOR_DORIS_ROW} 而非 VERIFIED。
 * 后者是刻意的失败关闭：单行表无法证明声明行数，不能默认放行。</p>
 */
final class LegacyPocEventVerificationPlugin implements PhysicalOutputVerifierPlugin {

    static final String SELECT_SQL = """
            SELECT output_content
            FROM data_platform_poc.poc_events
            WHERE task_id = ?
              AND attempt_id = ?
              AND fencing_token = ?
              AND claim_generation = ?
            """;

    private static final String LEGACY_SCHEMA_FINGERPRINT_SOURCE = "worker-runtime-simulation-output/v1";

    private final JdbcTemplate jdbcTemplate;

    LegacyPocEventVerificationPlugin(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Override
    public String table() {
        return PhysicalOutputVerifierPluginRegistry.LEGACY_TABLE;
    }

    @Override
    public PhysicalOutputVerifier.VerificationResult verify(
            PhysicalOutputVerifier.VerificationRequest request,
            DorisPhysicalLocators.ParsedLocator locator) {
        return verify(request, locator, false);
    }

    /**
     * 旧版回退核验。
     *
     * <p>抽取前该方法也是「未匹配任何按表分支」的默认回退，因此本方法同时供
     * {@link DorisPhysicalOutputVerifier} 在遇到未注册表时调用，保证回退行为不变。</p>
     */
    PhysicalOutputVerifier.VerificationResult verify(
            PhysicalOutputVerifier.VerificationRequest request,
            DorisPhysicalLocators.ParsedLocator locator,
            boolean workerOutputV2) {
        final List<String> rows;
        try {
            rows = jdbcTemplate.query(
                    SELECT_SQL,
                    (resultSet, rowNum) -> resultSet.getString("output_content"),
                    locator.taskId(), locator.attemptId(), locator.fencingToken(), locator.claimGeneration());
        } catch (DataAccessException exception) {
            return PhysicalOutputVerifier.VerificationResult.indeterminate("DORIS_QUERY_FAILED");
        }
        if (rows.isEmpty()) {
            return PhysicalOutputVerifier.VerificationResult.notFound("DORIS_OBJECT_NOT_FOUND");
        }
        if (rows.size() != 1 || rows.getFirst() == null) {
            return PhysicalOutputVerifier.VerificationResult.indeterminate("DORIS_RESULT_AMBIGUOUS");
        }

        final byte[] content;
        if (workerOutputV2) {
            try {
                content = WorkerOutputContentContract.utf8Bytes(rows.getFirst());
            } catch (WorkerOutputContentContract.WorkerOutputContentException exception) {
                return PhysicalOutputVerifier.VerificationResult.mismatch(
                        exception.code(), null, null, null, null, null);
            }
        } else {
            content = rows.getFirst().getBytes(StandardCharsets.UTF_8);
        }
        String digest = DorisVerificationSupport.sha256Hex(content);
        String objectVersion = "sha256:" + digest;
        long byteSize = content.length;
        OutputManifest.Member member = request.member();
        if (!member.physicalObjectVersion().equals(objectVersion)) {
            return PhysicalOutputVerifier.VerificationResult.mismatch(
                    "PHYSICAL_OBJECT_VERSION_MISMATCH", objectVersion, null, digest, null, byteSize);
        }
        if (member.contentDigest() != null && !member.contentDigest().equalsIgnoreCase(digest)) {
            return PhysicalOutputVerifier.VerificationResult.mismatch(
                    "CONTENT_DIGEST_MISMATCH", objectVersion, null, digest, null, byteSize);
        }
        if (member.byteSize() != null && member.byteSize() != byteSize) {
            return PhysicalOutputVerifier.VerificationResult.mismatch(
                    "BYTE_SIZE_MISMATCH", objectVersion, null, digest, null, byteSize);
        }
        String schemaDigest = workerOutputV2
                ? PocReadModel.workerOutputSchemaDigestV2()
                : DorisVerificationSupport.sha256Hex(
                        LEGACY_SCHEMA_FINGERPRINT_SOURCE.getBytes(StandardCharsets.UTF_8));
        if (!schemaDigest.equalsIgnoreCase(member.schemaDigest())) {
            return PhysicalOutputVerifier.VerificationResult.mismatch(
                    "SCHEMA_DIGEST_UNSUPPORTED_OR_MISMATCH", objectVersion, schemaDigest, digest, null, byteSize);
        }
        if (workerOutputV2) {
            return WorkerOutputV2Verification.verifyContent(
                    member, content, objectVersion, schemaDigest, digest, byteSize);
        }
        if (member.rowCount() != null) {
            return PhysicalOutputVerifier.VerificationResult.indeterminate(
                    "ROW_COUNT_NOT_AVAILABLE_FOR_DORIS_ROW");
        }
        return PhysicalOutputVerifier.VerificationResult.verified(
                objectVersion, schemaDigest, digest, null, byteSize);
    }
}
