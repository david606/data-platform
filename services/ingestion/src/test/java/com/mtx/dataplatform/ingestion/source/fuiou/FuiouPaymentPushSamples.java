package com.mtx.dataplatform.ingestion.source.fuiou;

import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

/**
 * 脱敏支付推送样本。证据等级 {@code SYNTHETIC_TEST}（独立合成密钥重算验签）。
 */
final class FuiouPaymentPushSamples {

    static final String SECRET = "synthetic-payment-secret-not-from-fuiou";
    static final String JSON = "application/json; charset=utf-8";
    static final String PAY_SSN_SUCCESS = "REDACTED_PAY_SSN";
    static final String PAY_SSN_REFUND = "REDACTED_PAY_SSN_REFUND";
    static final String MCHNT_CD = "REDACTED_MCHNT";

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private FuiouPaymentPushSamples() {
    }

    static String unsigned(String resourceName) {
        try (InputStream input = FuiouPaymentPushSamples.class.getResourceAsStream("/fuiou/" + resourceName)) {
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
}
