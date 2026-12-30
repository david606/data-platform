package com.mtx.dataplatform.ingestion.source.fuiou;

import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

/**
 * PE-43 脱敏生产订单推送样本。
 *
 * <p>证据等级：{@code SYNTHETIC_TEST}（测试密钥重算验签）+ 脱敏生产结构。
 * 不得描述为真实富友平台验签。</p>
 */
final class FuiouOrderPushSamples {

    static final String SECRET = "synthetic-secret-not-from-fuiou";
    static final String JSON = "application/json; charset=utf-8";
    static final String ORDER_NO_01 = "1000000001";
    static final String ORDER_NO_02 = "1000000002";
    static final String ORDER_NO_03 = "1000000003";
    static final String MCHNT_CD = "REDACTED";

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private FuiouOrderPushSamples() {
    }

    static String unsigned(String resourceName) {
        try (InputStream input = FuiouOrderPushSamples.class.getResourceAsStream("/fuiou/" + resourceName)) {
            if (input == null) {
                throw new IllegalStateException("missing sample " + resourceName);
            }
            return new String(input.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException exception) {
            throw new IllegalStateException(exception);
        }
    }

    static byte[] signed(String resourceName) {
        return signedBody(unsigned(resourceName), SECRET);
    }

    static byte[] signedBody(String unsignedJson, String secret) {
        FuiouSignatureVerifier verifier = new FuiouSignatureVerifier(secret, MAPPER);
        FuiouSignatureVerifier.SignParts parts = verifier.parseSign(unsignedJson);
        String keySign = verifier.sign(parts.bodyWithoutSign());
        String signed = unsignedJson.replace(parts.keySign(), keySign);
        return signed.getBytes(StandardCharsets.UTF_8);
    }

    /** 把已签名正文的 keySign 改成明显错误值；必须匹配原文空白，否则篡改会静默失败。 */
    static String tamperKeySign(byte[] signedBody) {
        String signed = new String(signedBody, StandardCharsets.UTF_8);
        String tampered = signed.replaceAll(
                "\"keySign\"\\s*:\\s*\"[0-9a-fA-F]{32}\"",
                "\"keySign\":\"ffffffffffffffffffffffffffffffff\"");
        if (tampered.equals(signed)) {
            throw new IllegalStateException("keySign field not found for tamper");
        }
        return tampered;
    }
}
