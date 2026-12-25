package com.mtx.dataplatform.platformmanagement.publication.manifest;

import org.springframework.jdbc.core.JdbcTemplate;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;

/**
 * Doris 物理核验的通用基础设施能力。
 *
 * <p><b>为什么独立成类</b>：表结构比对、类型归一化与摘要计算是<b>所有</b>按表核验共用的技术能力，
 * 与任何渠道、任何业务表无关。I-2 抽取时把这段能力从 {@code DorisPhysicalOutputVerifier}
 * 中提出来，使各插件不必各自复制一份 —— 这属于「保留通用基础设施验证能力」，
 * 不引入新的判断力，也不改变任何既有核验口径。</p>
 *
 * <p><b>不变式</b>：{@link #schemaDigest(List)} 的拼接格式（{@code name|type|NULL|KEY} 换行连接）
 * 与归一化规则必须与抽取前逐字符一致，否则已发布数据集的 {@code schemaDigest} 会全部失配。</p>
 */
public final class DorisVerificationSupport {

    private DorisVerificationSupport() {
    }

    /** 物理表的一列：列名、归一化类型、是否可空、是否主键。 */
    public record ColumnSchema(String name, String type, boolean nullable, boolean key) {
    }

    /**
     * 按 {@code DESC <table>} 读回真实物理结构。
     *
     * <p>列序以数据库返回顺序为准，调用方的期望结构必须按同一顺序声明。</p>
     */
    public static List<ColumnSchema> describe(JdbcTemplate jdbcTemplate, String describeSql) {
        return jdbcTemplate.query(describeSql, (rs, rowNum) -> new ColumnSchema(
                rs.getString("Field"),
                normalizeType(rs.getString("Type")),
                normalizeBoolean(rs.getString("Null")),
                normalizeBoolean(rs.getString("Key"))));
    }

    public static String normalizeType(String type) {
        return type == null ? "" : type.replaceAll("\\s+", "").toUpperCase(Locale.ROOT);
    }

    public static boolean normalizeBoolean(String value) {
        return value != null && ("true".equalsIgnoreCase(value)
                || "yes".equalsIgnoreCase(value) || "1".equals(value));
    }

    /**
     * 结构指纹：列定义按声明顺序、以竖线分隔、换行拼接后的 SHA-256。
     *
     * <p>可空性与主键参与摘要，因此 {@code DESC} 与契约声明任一处不一致都会改变摘要值，
     * 从而以 {@code SCHEMA_MISMATCH} 失败关闭，而不是静默通过。</p>
     */
    public static String schemaDigest(List<ColumnSchema> schema) {
        String descriptor = String.join("\n", schema.stream()
                .map(column -> column.name() + "|" + column.type() + "|"
                        + (column.nullable() ? "NULL" : "NOT_NULL") + "|"
                        + (column.key() ? "KEY" : "VALUE"))
                .toList());
        return sha256Hex(descriptor.getBytes(StandardCharsets.UTF_8));
    }

    /**
     * 单行物理证据的五连校验：对象版本 → 内容摘要 → 结构摘要 → 行数 → 字节数。
     *
     * <p>抽取前这段序列在 6 个按表方法中逐字重复（每处约 30 行）。它是「单行事实表如何裁决」
     * 的通用技术能力，与表、渠道、业务字段无关，因此收敛为一处；错误码与返回的观测值
     * 与抽取前完全一致，顺序也一致（首个不匹配即返回）。</p>
     *
     * @param rowSchemaDigest 行契约声明的结构摘要（各 {@code XxxRow.schemaDigest()}）
     */
    public static PhysicalOutputVerifier.VerificationResult verifySingleRowEvidence(
            OutputManifest.Member member,
            byte[] canonicalBytes,
            String contentDigest,
            String rowSchemaDigest) {
        String objectVersion = "sha256:" + contentDigest;
        long byteSize = canonicalBytes.length;
        if (!member.physicalObjectVersion().equals(objectVersion)) {
            return PhysicalOutputVerifier.VerificationResult.mismatch(
                    "PHYSICAL_OBJECT_VERSION_MISMATCH", objectVersion, rowSchemaDigest,
                    contentDigest, 1L, byteSize);
        }
        if (member.contentDigest() == null || !member.contentDigest().equalsIgnoreCase(contentDigest)) {
            return PhysicalOutputVerifier.VerificationResult.mismatch(
                    "CONTENT_DIGEST_MISMATCH", objectVersion, rowSchemaDigest,
                    contentDigest, 1L, byteSize);
        }
        if (!rowSchemaDigest.equalsIgnoreCase(member.schemaDigest())) {
            return PhysicalOutputVerifier.VerificationResult.mismatch(
                    "SCHEMA_DIGEST_MISMATCH", objectVersion, rowSchemaDigest,
                    contentDigest, 1L, byteSize);
        }
        if (member.rowCount() != null && member.rowCount() != 1L) {
            return PhysicalOutputVerifier.VerificationResult.mismatch(
                    "ROW_COUNT_MISMATCH", objectVersion, rowSchemaDigest,
                    contentDigest, 1L, byteSize);
        }
        if (member.byteSize() != null && member.byteSize() != byteSize) {
            return PhysicalOutputVerifier.VerificationResult.mismatch(
                    "BYTE_SIZE_MISMATCH", objectVersion, rowSchemaDigest,
                    contentDigest, 1L, byteSize);
        }
        return PhysicalOutputVerifier.VerificationResult.verified(
                objectVersion, rowSchemaDigest, contentDigest, 1L, byteSize);
    }

    /**
     * Manifest 成员是否完整声明了单行物理对象所需的全部证据。
     *
     * <p>缺失任一证据都必须失败关闭：无法核验时不得把 Manifest 登记视为物理验证通过。</p>
     */
    public static boolean hasCompleteRowEvidence(OutputManifest.Member member) {
        return member.physicalObjectVersion() != null && member.schemaDigest() != null
                && member.contentDigest() != null && member.rowCount() != null
                && member.byteSize() != null;
    }

    public static String sha256Hex(byte[] content) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }
}
