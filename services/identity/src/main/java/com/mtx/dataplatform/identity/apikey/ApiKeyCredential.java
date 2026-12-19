package com.mtx.dataplatform.identity.apikey;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * <pre>
 * 一个 API Key 凭证的不可变快照。
 * 用途：把凭证的「识别信息」与「校验材料」分离，使明文永不进入存储和日志。
 *
 * 1. 存储的只有 {@code secretHash}（SHA-256 十六进制），不保存明文。
 * 2. {@code keyId} 是公开的凭证标识，可出现在日志中，用于轮换与排障。
 * 3. {@code callerId} 是认证通过后写入下游的可信调用方标识。
 * 4. {@code enabled} 与 {@code expiresAt} 共同决定凭证是否仍然有效。
 * </pre>
 */
public record ApiKeyCredential(
        String keyId,
        String callerId,
        byte[] secretHash,
        boolean enabled,
        Instant expiresAt
) {

    private static final Pattern SAFE_IDENTIFIER = Pattern.compile("[A-Za-z0-9_-][A-Za-z0-9._-]{0,63}");
    private static final Pattern SHA256_HEX = Pattern.compile("[0-9a-f]{64}");

    public ApiKeyCredential {
        requireIdentifier(keyId, "keyId");
        requireIdentifier(callerId, "callerId");
        Objects.requireNonNull(secretHash, "secretHash");
        if (secretHash.length != 32) {
            throw new IllegalArgumentException("secretHash must be a SHA-256 digest (32 bytes)");
        }
        // 过期时间为可选：null 表示不设过期，但轮换机制仍可禁用该凭证。
        secretHash = secretHash.clone();
    }

    @Override
    public byte[] secretHash() {
        // 防御性复制：记录持有的字节数组不得被外部修改。
        return secretHash.clone();
    }

    /** 凭证是否在给定时刻可用：必须启用、未过期。 */
    public boolean isUsableAt(Instant now) {
        Objects.requireNonNull(now, "now");
        return enabled && (expiresAt == null || now.isBefore(expiresAt));
    }

    /**
     * 以恒定时间比较凭证哈希，避免按字节短路造成的时序侧信道。
     */
    public boolean matches(String presentedSecret) {
        if (presentedSecret == null || presentedSecret.isEmpty()) {
            return false;
        }
        return MessageDigest.isEqual(secretHash, hashSecret(presentedSecret));
    }

    /**
     * 计算 API Key 明文的 SHA-256 十六进制。
     *
     * <p>POC 阶段采用单轮 SHA-256：凭证是平台生成的高熵随机串（而非用户口令），
     * 不需要口令哈希的慢速派生；真正需要的是「不存明文」和「恒定时间比较」。</p>
     */
    public static byte[] hashSecret(String secret) {
        Objects.requireNonNull(secret, "secret");
        try {
            return MessageDigest.getInstance("SHA-256").digest(secret.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }

    /** 解析配置中提供的十六进制哈希；格式错误时立即失败，避免带病启动。 */
    public static byte[] parseSecretHash(String hex) {
        if (hex == null || !SHA256_HEX.matcher(hex).matches()) {
            throw new IllegalArgumentException("secret hash must be a lowercase 64-character SHA-256 hex");
        }
        return HexFormat.of().parseHex(hex);
    }

    private static void requireIdentifier(String value, String name) {
        if (value == null || !SAFE_IDENTIFIER.matcher(value).matches()) {
            throw new IllegalArgumentException(name + " is invalid");
        }
    }
}
