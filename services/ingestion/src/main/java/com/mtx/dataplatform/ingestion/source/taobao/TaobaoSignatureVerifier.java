package com.mtx.dataplatform.ingestion.source.taobao;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;
import java.util.TreeMap;

/**
 * 淘宝闪购回调验签（MD5 大写）。
 *
 * <p><b>算法来源</b>：旧系统 {@code TaobaoSignVerifier.verifyByType12}。生产接入路径对
 * 包括 217 在内的全部已登记类型都调用该方法；同文件中的 {@code verifyByType217}
 * 未被入口路由，本实现不采用。</p>
 *
 * <p>规则：去掉 {@code signature}，其余非空字段按 key 字典序拼接
 * {@code key=value}（无分隔符），末尾追加 {@code appSecret}，UTF-8 MD5 后取大写十六进制。
 * 比较忽略大小写。值节点用 {@code asText()}，对象或数组用 {@code toString()}。</p>
 *
 * <p><b>证据边界</b>：本类正确性只由合成密钥测试证明。真实淘宝平台验签为
 * {@code UNVERIFIED}。</p>
 */
public final class TaobaoSignatureVerifier {

    public enum Outcome {
        VERIFIED,
        REJECTED,
        SIGNATURE_MISSING,
        NOT_CONFIGURED
    }

    private final String appSecret;
    private final ObjectMapper mapper;

    public TaobaoSignatureVerifier(String appSecret, ObjectMapper mapper) {
        this.appSecret = appSecret == null ? "" : appSecret.trim();
        this.mapper = mapper;
    }

    public boolean configured() {
        return !appSecret.isBlank();
    }

    public Outcome verify(byte[] rawBody, String signature) {
        if (!configured()) {
            return Outcome.NOT_CONFIGURED;
        }
        if (signature == null || signature.isBlank()) {
            return Outcome.SIGNATURE_MISSING;
        }
        String expected = sign(rawBody);
        if (expected == null) {
            return Outcome.REJECTED;
        }
        return expected.equalsIgnoreCase(signature.trim()) ? Outcome.VERIFIED : Outcome.REJECTED;
    }

    /**
     * 按旧系统 {@code verifyByType12} 复算签名。JSON 非法时返回 {@code null}。
     */
    public String sign(byte[] rawBody) {
        if (!configured() || rawBody == null || rawBody.length == 0) {
            return null;
        }
        try {
            JsonNode root = mapper.readTree(rawBody);
            if (root == null || !root.isObject()) {
                return null;
            }
            TreeMap<String, String> sortedParams = new TreeMap<>();
            root.fields().forEachRemaining(entry -> {
                JsonNode value = entry.getValue();
                if (!"signature".equals(entry.getKey()) && value != null && !value.isNull()) {
                    sortedParams.put(
                            entry.getKey(),
                            value.isValueNode() ? value.asText() : value.toString());
                }
            });
            StringBuilder content = new StringBuilder();
            sortedParams.forEach((key, value) -> content.append(key).append("=").append(value));
            content.append(appSecret);
            return md5Upper(content.toString());
        } catch (Exception exception) {
            return null;
        }
    }

    private static String md5Upper(String content) {
        try {
            byte[] digest = MessageDigest.getInstance("MD5")
                    .digest(content.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().withUpperCase().formatHex(digest);
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("MD5 is unavailable", exception);
        }
    }

    static String normalizeSignature(String signature) {
        return signature == null ? null : signature.trim().toUpperCase(Locale.ROOT);
    }
}
