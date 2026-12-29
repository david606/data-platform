package com.mtx.dataplatform.ingestion.source.fuiou;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 富友支付推送：原文验签、ACK、幂等与冲突。证据等级 SYNTHETIC_TEST。
 */
@ActiveProfiles("test")
@SpringBootTest(properties = {
        "ingestion.outbox.publisher.enabled=false",
        "ingestion.fuiou.payment.callback-secret=synthetic-payment-secret-not-from-fuiou",
        "ingestion.fuiou.payment.request-url=/payment/store-push",
        "ingestion.fuiou.payment.require-signature=true"
})
class FuiouPaymentCallbackServiceIntegrationTest {

    @Autowired private FuiouPaymentCallbackService service;
    @Autowired private FuiouRawCallbackRepository rawCallbacks;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private ObjectMapper objectMapper;

    private final List<String> touchedIngestionIds = new ArrayList<>();

    @AfterEach
    void cleanFixtures() {
        for (String ingestionId : touchedIngestionIds) {
            jdbc.update("""
                    DELETE FROM ingestion_event_outbox WHERE event_id IN
                    (SELECT event_id FROM ingestion_record WHERE ingestion_id = ?)
                    """, ingestionId);
            jdbc.update("DELETE FROM ingestion_record WHERE ingestion_id = ?", ingestionId);
        }
        touchedIngestionIds.clear();
        jdbc.update("DELETE FROM ingestion_source_raw_callback WHERE source_id = 'fuiou-payment-push'");
    }

    private void track(String ingestionId) {
        if (ingestionId != null) {
            touchedIngestionIds.add(ingestionId);
        }
    }

    @Test
    @DisplayName("SYNTHETIC_TEST: 支付成功样本原文验签通过")
    void payState1IsAccepted() throws Exception {
        var result = service.handle(FuiouPaymentPushSamples.JSON,
                FuiouPaymentPushSamples.signed("payment-push-paystate-1.json"));
        track(result.ingestionId());
        assertThat(result.acknowledged()).isTrue();
        assertThat(result.ackBody()).isEqualTo("{\"resultCode\":\"000000\",\"resultMsg\":\"成功\"}");
        assertThat(jdbc.queryForObject(
                "SELECT source_id FROM ingestion_record WHERE ingestion_id = ?",
                String.class, result.ingestionId())).isEqualTo("fuiou-payment-push");
        assertThat(jdbc.queryForObject(
                "SELECT business_event_type FROM ingestion_record WHERE ingestion_id = ?",
                String.class, result.ingestionId())).isEqualTo("PAYMENT");
        assertThat(jdbc.queryForObject(
                "SELECT source_event_id FROM ingestion_record WHERE ingestion_id = ?",
                String.class, result.ingestionId())).isEqualTo(FuiouPaymentPushSamples.PAY_SSN_SUCCESS);
        JsonNode stored = objectMapper.readTree(jdbc.queryForObject(
                "SELECT raw_payload FROM ingestion_record WHERE ingestion_id = ?",
                byte[].class, result.ingestionId()));
        assertThat(stored.path("source_pay_ssn").asText()).isEmpty();
        assertThat(stored.path("fy_settle").asText()).isEqualTo("true");
        assertThat(stored.path("pay_state").asText()).isEqualTo("1");
    }

    @Test
    @DisplayName("SYNTHETIC_TEST: 退款样本原文验签通过")
    void payState2IsAccepted() {
        var result = service.handle(FuiouPaymentPushSamples.JSON,
                FuiouPaymentPushSamples.signed("payment-push-paystate-2.json"));
        track(result.ingestionId());
        assertThat(result.acknowledged()).isTrue();
        assertThat(jdbc.queryForObject(
                "SELECT source_event_id FROM ingestion_record WHERE ingestion_id = ?",
                String.class, result.ingestionId())).isEqualTo(FuiouPaymentPushSamples.PAY_SSN_REFUND);
    }

    @Test
    @DisplayName("SYNTHETIC_TEST: 错误签名拒绝，不写 ingestion_record")
    void invalidSignatureDoesNotWriteStorage() {
        byte[] body = FuiouPaymentPushSamples.signed("payment-push-paystate-1.json");
        String tampered = new String(body, StandardCharsets.UTF_8)
                .replaceAll("\"keySign\":\"[0-9a-fA-F]{32}\"", "\"keySign\":\"ffffffffffffffffffffffffffffffff\"");
        long before = jdbc.queryForObject(
                "SELECT COUNT(*) FROM ingestion_record WHERE source_id = 'fuiou-payment-push'", Long.class);

        var result = service.handle(FuiouPaymentPushSamples.JSON, tampered.getBytes(StandardCharsets.UTF_8));

        assertThat(result.acknowledged()).isFalse();
        assertThat(result.ackBody()).contains("\"resultCode\":\"999999\"");
        assertThat(result.ackBody()).contains("verify sign failed.");
        assertThat(result.ingestionId()).isNull();
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM ingestion_record WHERE source_id = 'fuiou-payment-push'", Long.class))
                .isEqualTo(before);
        var evidence = rawCallbacks.find(FuiouPaymentPushSamples.PAY_SSN_SUCCESS, "payment-store-push");
        assertThat(evidence.failureCode()).isEqualTo("FUIOU_SIGNATURE_INVALID");
    }

    @Test
    @DisplayName("同一 paySsn 相同正文幂等复用")
    void repeatedPushIsIdempotent() {
        byte[] body = FuiouPaymentPushSamples.signed("payment-push-paystate-1.json");
        var first = service.handle(FuiouPaymentPushSamples.JSON, body);
        track(first.ingestionId());
        var second = service.handle(FuiouPaymentPushSamples.JSON, body);
        track(second.ingestionId());
        assertThat(second.duplicate()).isTrue();
        assertThat(second.ingestionId()).isEqualTo(first.ingestionId());
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM ingestion_record WHERE source_id = ? AND source_event_id = ?",
                Integer.class, "fuiou-payment-push", FuiouPaymentPushSamples.PAY_SSN_SUCCESS))
                .isEqualTo(1);
    }

    @Test
    @DisplayName("同一 paySsn 不同正文冲突失败")
    void samePaySsnDifferentBodyConflicts() {
        byte[] firstBody = FuiouPaymentPushSamples.signed("payment-push-paystate-1.json");
        var first = service.handle(FuiouPaymentPushSamples.JSON, firstBody);
        track(first.ingestionId());
        String unsigned = FuiouPaymentPushSamples.unsigned("payment-push-paystate-1.json")
                .replace("\"payAmt\": 1500", "\"payAmt\": 1501");
        byte[] secondBody = FuiouPaymentPushSamples.signedBody(unsigned, FuiouPaymentPushSamples.SECRET);
        var second = service.handle(FuiouPaymentPushSamples.JSON, secondBody);
        assertThat(second.acknowledged()).isFalse();
        assertThat(second.code()).isEqualTo("PAYMENT_PAYLOAD_CONFLICT");
        assertThat(second.ackBody()).contains("\"resultCode\":\"999999\"");
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM ingestion_record WHERE source_id = ? AND source_event_id = ?",
                Integer.class, "fuiou-payment-push", FuiouPaymentPushSamples.PAY_SSN_SUCCESS))
                .isEqualTo(1);
    }
}
