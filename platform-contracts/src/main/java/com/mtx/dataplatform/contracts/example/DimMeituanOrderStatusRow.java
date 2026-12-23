package com.mtx.dataplatform.contracts.example;

import com.mtx.dataplatform.contracts.CanonicalRow;
import com.mtx.dataplatform.contracts.ClaimOutputSchema;
import com.mtx.dataplatform.contracts.ClaimRowCanonicalizer;

import java.util.List;
import java.util.regex.Pattern;

/**
 * 美团订单状态维度物理行契约（{@code dim_meituan_order_status}）。
 *
 * <p><b>一条 DIM 记录代表什么</b>：<b>一个状态码的含义，以及它的语义是否已确认、能否用于业务决策</b>。
 * 它是订单事实表（{@code dwd_meituan_order}）的<b>参照维度</b>，不是订单事实本身：
 * 同一 {@code raw_status} 不携带任何订单、金额或时间信息。</p>
 *
 * <p><b>为什么选「订单状态」而不是「门店 / 商品」维度</b>（这是本任务的关键判断）：</p>
 * <ul>
 *   <li>dev 真实数据显示 {@code poi_code = 2000001} 对应<b>三个不同的 {@code poi_name}</b>
 *       （{@code E2E02合成门店} / {@code E3C合成门店} / {@code E2E02D合成门店}）外加一条 {@code NULL}。
 *       也就是说<b>一条订单快照无法确定 {@code poi_code → poi_name}</b>。若据此建门店维，
 *       等于把其中某个名字当成「主数据」，即编造维度属性 —— 任务明确禁止。</li>
 *   <li>{@code raw_status → order_status} 是<b>单条 ODS 行的纯函数</b>，且语义已在
 *       {@code DE-EXAMPLE-P1-specification.md} §7.3 中逐值标注证据等级，有真实依据。</li>
 *   <li>{@code payType} 的语义映射尚未验证（遗留项 L3/L4），据此建支付方式维同样属于编造。</li>
 * </ul>
 *
 * <p><b>状态纪律（与 DWD 完全一致）</b>：{@code raw_status} 逐字保留来源值；
 * {@code order_status} 是标准化值；{@code status_mapping_evidence} 记录证据等级；
 * {@code business_usable} 仅由证据等级派生，表示「码的语义是否可信」，<b>不表示订单当前状态</b>。</p>
 *
 * <p><b>物理身份</b>：Claim 四元组。同一 {@code raw_status} 可能出现在多个 Claim 产生的多行中
 * （与 DWD 的「一次观测一行」约束一致）；消费方按 {@code raw_status} 去重并取最高
 * {@code mapping_rule_version}，平台不代为做跨 Claim 的 upsert。</p>
 *
 * <p><b>无空值列</b>：本类型所有列都必须有值。每个属性要么逐字来自来源行，
 * 要么由显式规则产生；不存在「缺失即未知」的列，因此不走可空解析入口。</p>
 */
public record DimMeituanOrderStatusRow(
        String taskId,
        String attemptId,
        long fencingToken,
        long claimGeneration,
        String rawStatus,
        String orderStatus,
        String statusMappingEvidence,
        String statusDescription,
        boolean businessUsable,
        String specReference,
        String mappingRuleVersion,
        String sourceTaskId,
        String sourceAttemptId,
        String sourceRawPayloadSha256
) implements CanonicalRow {

    public static final String LOGICAL_OBJECT_ID = "dim-meituan-order-status";
    public static final String STORAGE_PROFILE_ID = "doris-example-dim-meituan-order-status-v1";
    public static final String OUTPUT_TYPE = "DIM_MEITUAN_ORDER_STATUS_V1";
    public static final String TABLE_NAME = "dim_meituan_order_status";

    private static final Pattern SAFE_IDENTITY = Pattern.compile("[A-Za-z0-9_-][A-Za-z0-9._-]{0,127}");
    private static final String ERROR_PREFIX = "DIM_MEITUAN_ORDER_STATUS";

    /**
     * 输出类型声明。列顺序即规范化字节的字段顺序，必须与
     * {@code deploy/compose/doris/dim_meituan_order_status.sql} 的物理表定义逐列一致。
     *
     * <p>{@code business_usable} 在规范化字节中编码为 {@code "true"} / {@code "false"}，
     * 与 Doris {@code BOOLEAN} 的 JDBC 读回值一一对应。</p>
     */
    public static final ClaimOutputSchema SCHEMA = new ClaimOutputSchema(
            OUTPUT_TYPE,
            TABLE_NAME,
            LOGICAL_OBJECT_ID,
            STORAGE_PROFILE_ID,
            String.join("\n",
                    "dim_meituan_order_status/v1",
                    "task_id|VARCHAR(128)|NOT_NULL|KEY",
                    "attempt_id|VARCHAR(128)|NOT_NULL|KEY",
                    "fencing_token|BIGINT|NOT_NULL|KEY",
                    "claim_generation|BIGINT|NOT_NULL|KEY",
                    "raw_status|VARCHAR(16)|NOT_NULL|VALUE",
                    "order_status|VARCHAR(32)|NOT_NULL|VALUE",
                    "status_mapping_evidence|VARCHAR(32)|NOT_NULL|VALUE",
                    "status_description|VARCHAR(512)|NOT_NULL|VALUE",
                    "business_usable|BOOLEAN|NOT_NULL|VALUE",
                    "spec_reference|VARCHAR(128)|NOT_NULL|VALUE",
                    "mapping_rule_version|VARCHAR(64)|NOT_NULL|VALUE",
                    "source_task_id|VARCHAR(128)|NOT_NULL|VALUE",
                    "source_attempt_id|VARCHAR(128)|NOT_NULL|VALUE",
                    "source_raw_payload_sha256|CHAR(64)|NOT_NULL|VALUE"),
            List.of(
                    new ClaimOutputSchema.Column("task_id", "VARCHAR(128)", true, false),
                    new ClaimOutputSchema.Column("attempt_id", "VARCHAR(128)", true, false),
                    new ClaimOutputSchema.Column("fencing_token", "BIGINT", true, false),
                    new ClaimOutputSchema.Column("claim_generation", "BIGINT", true, false),
                    new ClaimOutputSchema.Column("raw_status", "VARCHAR(16)", false, false),
                    new ClaimOutputSchema.Column("order_status", "VARCHAR(32)", false, false),
                    new ClaimOutputSchema.Column("status_mapping_evidence", "VARCHAR(32)", false, false),
                    new ClaimOutputSchema.Column("status_description", "VARCHAR(512)", false, false),
                    new ClaimOutputSchema.Column("business_usable", "BOOLEAN", false, false),
                    new ClaimOutputSchema.Column("spec_reference", "VARCHAR(128)", false, false),
                    new ClaimOutputSchema.Column("mapping_rule_version", "VARCHAR(64)", false, false),
                    new ClaimOutputSchema.Column("source_task_id", "VARCHAR(128)", false, false),
                    new ClaimOutputSchema.Column("source_attempt_id", "VARCHAR(128)", false, false),
                    new ClaimOutputSchema.Column("source_raw_payload_sha256", "CHAR(64)", false, false))
    );

    public static final String TABLE = SCHEMA.table();

    public DimMeituanOrderStatusRow {
        requireIdentity(taskId, "taskId");
        requireIdentity(attemptId, "attemptId");
        if (fencingToken < 1 || claimGeneration < 1) {
            throw new IllegalArgumentException(ERROR_PREFIX + "_CLAIM_IDENTITY_INVALID");
        }
        requireText(rawStatus, "raw_status", SCHEMA.maxCharacterLength("raw_status"));
        requireText(orderStatus, "order_status", SCHEMA.maxCharacterLength("order_status"));
        requireText(statusMappingEvidence, "status_mapping_evidence",
                SCHEMA.maxCharacterLength("status_mapping_evidence"));
        requireText(statusDescription, "status_description",
                SCHEMA.maxCharacterLength("status_description"));
        requireText(specReference, "spec_reference", SCHEMA.maxCharacterLength("spec_reference"));
        requireText(mappingRuleVersion, "mapping_rule_version",
                SCHEMA.maxCharacterLength("mapping_rule_version"));
        requireText(sourceTaskId, "source_task_id", SCHEMA.maxCharacterLength("source_task_id"));
        requireText(sourceAttemptId, "source_attempt_id", SCHEMA.maxCharacterLength("source_attempt_id"));
        if (sourceRawPayloadSha256 == null || !sourceRawPayloadSha256.matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException(ERROR_PREFIX + "_SOURCE_DIGEST_INVALID");
        }
    }

    public static String schemaDigest() {
        return SCHEMA.schemaDigest();
    }

    @Override
    public byte[] canonicalBytes() {
        // 本类型无空值列，因此使用严格编码入口：任何 null 都会立刻失败，而不是被编码成 NULL。
        return ClaimRowCanonicalizer.canonicalBytes(List.of(
                taskId, attemptId, Long.toString(fencingToken), Long.toString(claimGeneration),
                rawStatus, orderStatus, statusMappingEvidence, statusDescription,
                Boolean.toString(businessUsable), specReference, mappingRuleVersion,
                sourceTaskId, sourceAttemptId, sourceRawPayloadSha256));
    }

    public String contentDigest() {
        return ClaimRowCanonicalizer.sha256Hex(canonicalBytes());
    }

    private static void requireIdentity(String value, String field) {
        if (value == null || !SAFE_IDENTITY.matcher(value).matches()) {
            throw new IllegalArgumentException(ERROR_PREFIX + "_IDENTITY_INVALID:" + field);
        }
    }

    private static void requireText(String value, String column, int maxLength) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(ERROR_PREFIX + "_TEXT_REQUIRED:" + column);
        }
        if (value.length() > maxLength) {
            throw new IllegalArgumentException(ERROR_PREFIX + "_TEXT_TOO_LONG:" + column);
        }
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof DimMeituanOrderStatusRow row
                && java.util.Arrays.equals(canonicalBytes(), row.canonicalBytes());
    }

    @Override
    public int hashCode() {
        return java.util.Arrays.hashCode(canonicalBytes());
    }

    @Override
    public String toString() {
        return "DimMeituanOrderStatusRow[rawStatus=" + rawStatus
                + ", orderStatus=" + orderStatus + ", businessUsable=" + businessUsable + "]";
    }
}
