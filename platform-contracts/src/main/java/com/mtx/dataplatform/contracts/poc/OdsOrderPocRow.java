package com.mtx.dataplatform.contracts.poc;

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
) {
    public static final String TABLE = "ods_order_poc";
    public static final String LOGICAL_OBJECT_ID = "ods-order-poc";
    public static final String STORAGE_PROFILE_ID = "doris-ods-order-poc-v1";
    public static final String OUTPUT_TYPE = "ODS_ORDER_POC_V1";

    private static final Pattern SAFE_IDENTITY = Pattern.compile("[A-Za-z0-9_-][A-Za-z0-9._-]{0,127}");
    private static final String SCHEMA_DESCRIPTOR = String.join("\n",
            "ods_order_poc/v1",
            "task_id|VARCHAR(128)|NOT_NULL|KEY",
            "attempt_id|VARCHAR(128)|NOT_NULL|KEY",
            "fencing_token|BIGINT|NOT_NULL|KEY",
            "claim_generation|BIGINT|NOT_NULL|KEY",
            "order_id|VARCHAR(128)|NOT_NULL|VALUE",
            "input_ref|VARCHAR(512)|NOT_NULL|VALUE",
            "input_version|VARCHAR(256)|NOT_NULL|VALUE",
            "input_content_type|VARCHAR(128)|NOT_NULL|VALUE",
            "raw_payload_sha256|CHAR(64)|NOT_NULL|VALUE"
    );

    public OdsOrderPocRow {
        requireIdentity(taskId, "taskId");
        requireIdentity(attemptId, "attemptId");
        if (fencingToken < 1 || claimGeneration < 1) {
            throw new IllegalArgumentException("ODS_ORDER_CLAIM_IDENTITY_INVALID");
        }
        requireText(orderId, "orderId", 128);
        requireText(inputRef, "inputRef", 512);
        requireText(inputVersion, "inputVersion", 256);
        requireText(inputContentType, "inputContentType", 128);
        if (rawPayloadSha256 == null || !rawPayloadSha256.matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException("ODS_ORDER_RAW_PAYLOAD_DIGEST_INVALID");
        }
    }

    public static String schemaDigest() {
        return sha256(SCHEMA_DESCRIPTOR.getBytes(StandardCharsets.UTF_8));
    }

    /**
     * 使用长度前缀和固定字段顺序生成摘要输入，避免分隔符碰撞及 JSON 属性顺序差异。
     */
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
