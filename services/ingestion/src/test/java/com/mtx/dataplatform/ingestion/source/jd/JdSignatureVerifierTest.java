package com.mtx.dataplatform.ingestion.source.jd;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;

class JdSignatureVerifierTest {

    private static final String OLD_APP_KEY = "app-1";
    private static final String OLD_SECRET = "0bcbe9d6e6124cf2aef2856a540f1326";
    private static final String OLD_ENCRYPTED =
            "8FvHJcQmVojAIU61SNaS1ermHN2UVWknueRHFSNf2q5EbxNNmznoTYpRu7ySc/8C"
                    + "uU+QGZ9UIBMCyTuFafY3PuszEokEKc8M1Qfv/+o15h5bIU8LXfwRKOCm3JYzZtTOv"
                    + "JVU0hk/USvtDgraToszFl2hQZjZN5gGH1af0X8vopo=";

    @Test
    @DisplayName("SYNTHETIC_TEST: 明文 Form MD5 大写验签可通过")
    void plainFormVerifiesWithTestSecret() {
        JdSignatureVerifier verifier = new JdSignatureVerifier(JdNewOrderSamples.SECRET, JdNewOrderSamples.APP_KEY);
        var form = JdFormDecoder.decode(JdNewOrderSamples.signedPlainForm());
        var result = verifier.verify(form);
        assertThat(result.outcome()).isEqualTo(JdSignatureVerifier.Outcome.VERIFIED);
        assertThat(result.encrypted()).isFalse();
        assertThat(result.paramJson()).contains(JdNewOrderSamples.BILL_ID);
    }

    @Test
    @DisplayName("SYNTHETIC_TEST: AES 密文 Form 解密后验签可通过")
    void encryptedFormVerifiesWithTestSecret() {
        JdSignatureVerifier verifier = new JdSignatureVerifier(JdNewOrderSamples.SECRET, JdNewOrderSamples.APP_KEY);
        var form = JdFormDecoder.decode(JdNewOrderSamples.signedEncryptedForm());
        var result = verifier.verify(form);
        assertThat(result.outcome()).isEqualTo(JdSignatureVerifier.Outcome.VERIFIED);
        assertThat(result.encrypted()).isTrue();
        assertThat(result.paramJson()).isEqualTo(JdNewOrderSamples.PARAM_JSON);
    }

    @Test
    @DisplayName("SYNTHETIC_TEST: 错误签名拒绝")
    void tamperedSignatureIsRejected() {
        JdSignatureVerifier verifier = new JdSignatureVerifier(JdNewOrderSamples.SECRET, JdNewOrderSamples.APP_KEY);
        var form = JdFormDecoder.decode(JdNewOrderSamples.tamperedSignForm());
        assertThat(verifier.verify(form).outcome()).isEqualTo(JdSignatureVerifier.Outcome.REJECTED);
    }

    @Test
    void missingSecretIsNotConfigured() {
        JdSignatureVerifier verifier = new JdSignatureVerifier(" ", JdNewOrderSamples.APP_KEY);
        assertThat(verifier.configured()).isFalse();
        assertThat(verifier.verify(JdFormDecoder.decode(JdNewOrderSamples.signedPlainForm())).outcome())
                .isEqualTo(JdSignatureVerifier.Outcome.NOT_CONFIGURED);
    }

    @Test
    @DisplayName("旧系统测试向量：密文与并行明文同时出现时解密并忽略明文")
    void oldSystemEncryptedFormIgnoresParallelPlaintext() {
        JdSignatureVerifier verifier = new JdSignatureVerifier(OLD_SECRET, OLD_APP_KEY);
        byte[] body = oldEncryptedForm(
                "token", "token-value",
                "app_key", OLD_APP_KEY,
                "sign", "8C30D1AB93E34E837D534BBE3C8E7EF2",
                "timestamp", "2026-09-01 18:29:58",
                "format", "json",
                "v", "1.0",
                "jd_param_json", "ignored-parallel-plaintext",
                "encrypt_jd_param_json", OLD_ENCRYPTED);
        var result = verifier.verify(JdFormDecoder.decode(body));
        assertThat(result.outcome()).isEqualTo(JdSignatureVerifier.Outcome.VERIFIED);
        assertThat(result.encrypted()).isTrue();
        assertThat(result.paramJson()).contains("\"billId\":\"232219501234567\"");
        assertThat(result.paramJson()).contains("\"statusId\":\"150\"");
        assertThat(result.paramJson()).contains("\"timestamp\":\"2022-08-14 17:24:44\"");
        assertThat(result.paramJson()).doesNotContain("ignored-parallel-plaintext");
    }

    private static byte[] oldEncryptedForm(String... keyValues) {
        StringBuilder result = new StringBuilder();
        for (int index = 0; index < keyValues.length; index += 2) {
            if (!result.isEmpty()) {
                result.append('&');
            }
            result.append(URLEncoder.encode(keyValues[index], StandardCharsets.UTF_8))
                    .append('=')
                    .append(URLEncoder.encode(keyValues[index + 1], StandardCharsets.UTF_8));
        }
        return result.toString().getBytes(StandardCharsets.UTF_8);
    }
}
