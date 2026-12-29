package com.mtx.dataplatform.ingestion.source.jd;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Base64;

/**
 * 京东 {@code encrypt_jd_param_json} 解密。
 *
 * <p>对齐旧系统 {@code JdCallbackSignatureVerifier}：{@code AES/CBC/NoPadding}，
 * key = appSecret 前 16 字符，IV = 后 16 字符，密文 Base64。解密后按 UTF-8 解码并
 * {@code trim()}，去掉 NoPadding 尾部填充。appSecret 长度必须不少于 32。
 * 本实现只用于合成测试密钥，不得描述为真实京东平台解密。</p>
 */
public final class JdAesCipher {

    private static final String TRANSFORMATION = "AES/CBC/NoPadding";
    private static final int BLOCK_SIZE = 16;
    private static final int MIN_SECRET_LENGTH = 32;

    private JdAesCipher() {
    }

    public static String decrypt(String appSecret, String base64Cipher) {
        if (appSecret == null || appSecret.length() < MIN_SECRET_LENGTH) {
            throw new JdProtocolException("JD_AES_KEY_INVALID");
        }
        if (base64Cipher == null || base64Cipher.isBlank()) {
            throw new JdProtocolException("JD_ENCRYPT_PARAM_MISSING");
        }
        byte[] key = appSecret.substring(0, BLOCK_SIZE).getBytes(StandardCharsets.UTF_8);
        byte[] iv = appSecret.substring(appSecret.length() - BLOCK_SIZE).getBytes(StandardCharsets.UTF_8);
        final byte[] cipherBytes;
        try {
            cipherBytes = Base64.getDecoder().decode(base64Cipher);
        } catch (IllegalArgumentException exception) {
            throw new JdProtocolException("JD_ENCRYPT_PARAM_INVALID", exception);
        }
        if (cipherBytes.length == 0 || cipherBytes.length % BLOCK_SIZE != 0) {
            throw new JdProtocolException("JD_ENCRYPT_PARAM_INVALID");
        }
        try {
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new IvParameterSpec(iv));
            byte[] plain = cipher.doFinal(cipherBytes);
            String text = new String(plain, StandardCharsets.UTF_8).trim();
            if (text.isEmpty()) {
                throw new JdProtocolException("JD_AES_DECRYPT_FAILED");
            }
            return text;
        } catch (JdProtocolException exception) {
            throw exception;
        } catch (Exception exception) {
            throw new JdProtocolException("JD_AES_DECRYPT_FAILED", exception);
        }
    }

    public static String encrypt(String appSecret, String plaintext) {
        if (appSecret == null || appSecret.length() < MIN_SECRET_LENGTH) {
            throw new IllegalArgumentException("JD_AES_KEY_INVALID");
        }
        byte[] key = appSecret.substring(0, BLOCK_SIZE).getBytes(StandardCharsets.UTF_8);
        byte[] iv = appSecret.substring(appSecret.length() - BLOCK_SIZE).getBytes(StandardCharsets.UTF_8);
        byte[] utf8 = plaintext.getBytes(StandardCharsets.UTF_8);
        int paddedLength = ((utf8.length + BLOCK_SIZE - 1) / BLOCK_SIZE) * BLOCK_SIZE;
        if (paddedLength == 0) {
            paddedLength = BLOCK_SIZE;
        }
        byte[] padded = Arrays.copyOf(utf8, paddedLength);
        try {
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"), new IvParameterSpec(iv));
            return Base64.getEncoder().encodeToString(cipher.doFinal(padded));
        } catch (Exception exception) {
            throw new IllegalStateException("JD_AES_ENCRYPT_FAILED", exception);
        }
    }
}
