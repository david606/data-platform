package com.mtx.dataplatform.contracts.transform;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 引用一次数据转换命令，作为 {@code inputRefs} 的第四种 scheme。
 *
 * <p>格式：{@code data-transform://{transformId}/{orderId}}</p>
 *
 * <p>本类不认识淘宝或任何渠道。{@code transformId} 只做标识符校验；
 * 未知转换由 {@code DATA_TRANSFORM} Executor 白名单拒绝。</p>
 *
 * <p>{@code version} 是规范化命令 JSON 的 SHA-256，小写十六进制。
 * 规范化 JSON 恰好两个字段且顺序固定，用字符串拼接构造。</p>
 */
public final class DataTransformReference {

    public static final String SCHEME = "data-transform://";

    private static final Pattern REF_PATTERN = Pattern.compile(
            "^data-transform://([a-z0-9-]{1,64})/([A-Za-z0-9._-]{1,128})$");

    private final String transformId;
    private final String orderId;

    private DataTransformReference(String transformId, String orderId) {
        this.transformId = transformId;
        this.orderId = orderId;
    }

    public static boolean matches(String ref) {
        return ref != null && REF_PATTERN.matcher(ref).matches();
    }

    public static DataTransformReference parse(String ref) {
        if (ref == null || ref.isBlank()) {
            throw new IllegalArgumentException("DATA_TRANSFORM_REFERENCE_REQUIRED");
        }
        Matcher matcher = REF_PATTERN.matcher(ref.trim());
        if (!matcher.matches()) {
            throw new IllegalArgumentException("DATA_TRANSFORM_REFERENCE_UNSUPPORTED");
        }
        return new DataTransformReference(matcher.group(1), matcher.group(2));
    }

    public static String format(String transformId, String orderId) {
        parse(SCHEME + transformId + "/" + orderId);
        return SCHEME + transformId + "/" + orderId;
    }

    public static String canonicalCommandJson(String transformId, String orderId) {
        parse(format(transformId, orderId));
        return "{\"transformId\":\"" + transformId + "\",\"orderId\":\"" + orderId + "\"}";
    }

    public static String version(String transformId, String orderId) {
        return sha256Hex(canonicalCommandJson(transformId, orderId).getBytes(StandardCharsets.UTF_8));
    }

    public String transformId() {
        return transformId;
    }

    public String orderId() {
        return orderId;
    }

    public String ref() {
        return format(transformId, orderId);
    }

    public String version() {
        return version(transformId, orderId);
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof DataTransformReference reference
                && transformId.equals(reference.transformId)
                && orderId.equals(reference.orderId);
    }

    @Override
    public int hashCode() {
        return Objects.hash(transformId, orderId);
    }

    @Override
    public String toString() {
        return ref();
    }

    private static String sha256Hex(byte[] content) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }
}
