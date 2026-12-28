package com.mtx.dataplatform.ingestion.source.fuiou;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;

class FuiouSignatureVerifierTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Test
    @DisplayName("SYNTHETIC_TEST: MD5(secret + 去掉 keySign 的原文) 可通过")
    void pe43SampleVerifiesWithTestSecret() {
        FuiouSignatureVerifier verifier = new FuiouSignatureVerifier(FuiouOrderPushSamples.SECRET, MAPPER);
        String signed = new String(FuiouOrderPushSamples.signed("order-push-01.json"), StandardCharsets.UTF_8);
        assertThat(verifier.verify(signed)).isEqualTo(FuiouSignatureVerifier.Outcome.VERIFIED);
    }

    @Test
    @DisplayName("SYNTHETIC_TEST: 错误签名拒绝")
    void tamperedSignatureIsRejected() {
        FuiouSignatureVerifier verifier = new FuiouSignatureVerifier(FuiouOrderPushSamples.SECRET, MAPPER);
        String signed = new String(FuiouOrderPushSamples.signed("order-push-01.json"), StandardCharsets.UTF_8);
        String tampered = signed.replaceAll("\"keySign\":\"[0-9a-fA-F]{32}\"",
                "\"keySign\":\"ffffffffffffffffffffffffffffffff\"");
        assertThat(verifier.verify(tampered)).isEqualTo(FuiouSignatureVerifier.Outcome.REJECTED);
    }

    @Test
    void missingSecretIsNotConfigured() {
        FuiouSignatureVerifier verifier = new FuiouSignatureVerifier(" ", MAPPER);
        assertThat(verifier.configured()).isFalse();
        assertThat(verifier.verify("{}")).isEqualTo(FuiouSignatureVerifier.Outcome.NOT_CONFIGURED);
    }
}
