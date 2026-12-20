package com.mtx.dataplatform.contracts.poc;

import com.mtx.dataplatform.contracts.CanonicalRow;
import com.mtx.dataplatform.contracts.ClaimOutputSchema;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * ODS Order POC V1 的物理行契约。
 *
 * <p>字段顺序、Schema Digest 和规范化字节编码由 contracts 模块统一定义，
 * Worker 写入端与 Platform Management 验证端必须复用同一规则，避免两端各自
 * 序列化后得到不同摘要。该契约只覆盖首期订单最小投影，不代表正式订单模型。</p>
 *
 * <p>Schema Digest 口径由 {@link #SCHEMA} 单点声明；本类的 {@link #schemaDigest()} 与
 * {@link #TABLE}、{@link #STORAGE_PROFILE_ID} 等常量全部从该声明派生，避免多份事实漂移。
 * 该摘要已与已发布的 {@code dataset.poc.ods-orders} 契约绑定，修改会使已 pin 旧摘要的
 * dataset_version 无法读取。</p>
 */
public record OdsOrderPocRow(
        String taskId,
        String attemptId,
        long fencingToken,
        long claimGeneration,
        String orderId,
        String inputRef,
        String inputVersion,
        String inputContentType,
        String rawPayloadSha256
) implements CanonicalRow {

    public static final String LOGICAL_OBJECT_ID = "ods-order-poc";
    public static final String STORAGE_PROFILE_ID = "doris-ods-order-poc-v1";
    public static final String OUTPUT_TYPE = "ODS_ORDER_POC_V1";

    /**
     * 输出类型声明：Claim 四元组为 Doris UNIQUE KEY，其余为业务 VALUE 列。
     *
     * <p>列顺序即 {@link #canonicalBytes()} 的字段顺序；类型必须与
     * {@code deploy/compose/doris/ods_order_poc.sql} 的物理表定义一致。</p>
     */
    public static final ClaimOutputSchema SCHEMA = new ClaimOutputSchema(
            OUTPUT_TYPE,
            "ods_order_poc",
            LOGICAL_OBJECT_ID,
            STORAGE_PROFILE_ID,
            String.join("\n",
                    "ods_order_poc/v1",
                    "task_id|VARCHAR(128)|NOT_NULL|KEY",
                    "attempt_id|VARCHAR(128)|NOT_NULL|KEY",
                    "fencing_token|BIGINT|NOT_NULL|KEY",
                    "claim_generation|BIGINT|NOT_NULL|KEY",
                    "order_id|VARCHAR(128)|NOT_NULL|VALUE",
                    "input_ref|VARCHAR(512)|NOT_NULL|VALUE",
                    "input_version|VARCHAR(256)|NOT_NULL|VALUE",
                    "input_content_type|VARCHAR(128)|NOT_NULL|VALUE",
                    "raw_payload_sha256|CHAR(64)|NOT_NULL|VALUE"),
            List.of(
                    new ClaimOutputSchema.Column("task_id", "VARCHAR(128)", true, false),
                    new ClaimOutputSchema.Column("attempt_id", "VARCHAR(128)", true, false),
                    new ClaimOutputSchema.Column("fencing_token", "BIGINT", true, false),
                    new ClaimOutputSchema.Column("claim_generation", "BIGINT", true, false),
                    new ClaimOutputSchema.Column("order_id", "VARCHAR(128)", false, false),
                    new ClaimOutputSchema.Column("input_ref", "VARCHAR(512)", false, false),
                    new ClaimOutputSchema.Column("input_version", "VARCHAR(256)", false, false),
                    new ClaimOutputSchema.Column("input_content_type", "VARCHAR(128)", false, false),
                    new ClaimOutputSchema.Column("raw_payload_sha256", "CHAR(64)", false, false))
    );

    /** 物理表名，派生自 {@link #SCHEMA}。 */
    public static final String TABLE = SCHEMA.table();

    private static final Pattern SAFE_IDENTITY = Pattern.compile("[A-Za-z0-9_-][A-Za-z0-9._-]{0,127}");

    public OdsOrderPocRow {
        requireIdentity(taskId, "taskId");
        requireIdentity(attemptId, "attemptId");
        if (fencingToken < 1 || claimGeneration < 1) {
            throw new IllegalArgumentException("ODS_ORDER_CLAIM_IDENTITY_INVALID");
        }
        requireText(orderId, "orderId", SCHEMA.maxCharacterLength("order_id"));
        requireText(inputRef, "inputRef", SCHEMA.maxCharacterLength("input_ref"));
        requireText(inputVersion, "inputVersion", SCHEMA.maxCharacterLength("input_version"));
        requireText(inputContentType, "inputContentType", SCHEMA.maxCharacterLength("input_content_type"));
        if (rawPayloadSha256 == null || !rawPayloadSha256.matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException("ODS_ORDER_RAW_PAYLOAD_DIGEST_INVALID");
        }
    }

    public static String schemaDigest() {
        return SCHEMA.schemaDigest();
    }

    /**
     * 使用长度前缀和固定字段顺序生成摘要输入，避免分隔符碰撞及 JSON 属性顺序差异。
     */
    @Override
    public byte[] canonicalBytes() {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        for (String value : List.of(
                taskId, attemptId, Long.toString(fencingToken), Long.toString(claimGeneration),
                orderId, inputRef, inputVersion, inputContentType, rawPayloadSha256)) {
            byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
            output.writeBytes(ByteBuffer.allocate(Integer.BYTES).putInt(bytes.length).array());
            output.writeBytes(bytes);
        }
        return output.toByteArray();
    }

    @Override
    public String contentDigest() {
        return sha256(canonicalBytes());
    }

    private static void requireIdentity(String value, String field) {
        if (value == null || !SAFE_IDENTITY.matcher(value).matches()) {
            throw new IllegalArgumentException("ODS_ORDER_" + field.toUpperCase() + "_INVALID");
        }
    }

    private static void requireText(String value, String field, int maxLength) {
        Objects.requireNonNull(value, field);
        if (value.isBlank() || value.length() > maxLength) {
            throw new IllegalArgumentException("ODS_ORDER_" + field.toUpperCase() + "_INVALID");
        }
    }

    private static String sha256(byte[] content) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }
}
