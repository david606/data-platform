package com.mtx.dataplatform.ingestion.source.jd;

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
 * 京东 newOrder：验签、ACK、Storage、幂等与非 newOrder 拒绝。
 *
 * <p>密钥为测试密钥。证据等级 SYNTHETIC_TEST，不是真实京东平台验签。</p>
 */
@ActiveProfiles("test")
@SpringBootTest(properties = {
        "ingestion.outbox.publisher.enabled=false",
        "ingestion.jd.app-secret=0123456789abcdef0123456789abcdef",
        "ingestion.jd.app-key=jd-test-app-key",
        "ingestion.jd.request-url=/jd/djsw/newOrder",
        "ingestion.jd.require-signature=true"
})
class JdCallbackServiceIntegrationTest {

    @Autowired private JdCallbackService service;
    @Autowired private JdRawCallbackRepository rawCallbacks;
    @Autowired private JdbcTemplate jdbc;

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
        jdbc.update("""
                DELETE FROM ingestion_event_outbox WHERE event_id IN (
                    SELECT event_id FROM ingestion_record WHERE source_id = 'jd-waimai-order-detail-query')
                """);
        jdbc.update("DELETE FROM ingestion_record WHERE source_id = 'jd-waimai-order-detail-query'");
        jdbc.update("DELETE FROM ingestion_source_raw_callback WHERE source_id IN ('jd-waimai-new-order','jd-waimai-order-detail-query')");
    }

    private void track(String ingestionId) {
        if (ingestionId != null) {
            touchedIngestionIds.add(ingestionId);
        }
    }

    @Test
    @DisplayName("SYNTHETIC_TEST: 正确签名通过，成功 ACK 发生在 Ingestion 提交之后")
    void validSignatureIsAcceptedAfterIngestionCommit() {
        var result = service.handle("newOrder", JdNewOrderSamples.FORM, JdNewOrderSamples.signedPlainForm());
        track(result.ingestionId());

        assertThat(result.acknowledged()).isTrue();
        assertThat(result.ackBody()).isEqualTo("{\"code\":\"0\",\"msg\":\"success\",\"data\":\"\"}");
        assertThat(result.ingestionId()).isNotBlank();
        assertThat(result.duplicate()).isFalse();
        assertThat(jdbc.queryForObject(
                "SELECT source_id FROM ingestion_record WHERE ingestion_id = ?",
                String.class, result.ingestionId())).isEqualTo("jd-waimai-new-order");
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM ingestion_record WHERE source_id = 'jd-waimai-order-detail-query' AND source_event_id = (SELECT source_event_id FROM ingestion_record WHERE ingestion_id = ?)",
                Long.class, result.ingestionId())).isEqualTo(1L);
        var evidence = rawCallbacks.find(JdNewOrderSamples.BILL_ID, "newOrder");
        assertThat(evidence.parseStatus()).isEqualTo("INGESTED");
        assertThat(evidence.ingestionId()).isEqualTo(result.ingestionId());
        assertThat(evidence.signatureStatus()).isEqualTo("VERIFIED");
    }

    @Test
    @DisplayName("SYNTHETIC_TEST: 验签失败返回成功 ACK，不写 ingestion_record")
    void invalidSignatureReturnsSuccessAckWithoutStorage() {
        long before = jdbc.queryForObject(
                "SELECT COUNT(*) FROM ingestion_record WHERE source_id = 'jd-waimai-new-order'", Long.class);

        var result = service.handle("newOrder", JdNewOrderSamples.FORM, JdNewOrderSamples.tamperedSignForm());

        assertThat(result.acknowledged()).isTrue();
        assertThat(result.ackBody()).isEqualTo("{\"code\":\"0\",\"msg\":\"success\",\"data\":\"\"}");
        assertThat(result.code()).isEqualTo("JD_SIGNATURE_INVALID");
        assertThat(result.ingestionId()).isNull();
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM ingestion_record WHERE source_id = 'jd-waimai-new-order'", Long.class))
                .isEqualTo(before);
        var evidence = rawCallbacks.find(JdNewOrderSamples.BILL_ID, "newOrder");
        assertThat(evidence).isNotNull();
        assertThat(evidence.failureCode()).isEqualTo("JD_SIGNATURE_INVALID");
    }

    @Test
    @DisplayName("缺少必要字段返回重试 ACK，不得伪装成功")
    void missingBillIdIsRetryNotSuccess() {
        byte[] body = JdNewOrderSamples.signedPlainForm(
                "{\"statusId\":\"32000\",\"timestamp\":\"2026-09-01 18:29:58\"}");
        long before = jdbc.queryForObject(
                "SELECT COUNT(*) FROM ingestion_record WHERE source_id = 'jd-waimai-new-order'", Long.class);
        var result = service.handle("newOrder", JdNewOrderSamples.FORM, body);
        assertThat(result.acknowledged()).isFalse();
        assertThat(result.ackBody()).contains("\"code\":\"-10000\"");
        assertThat(result.code()).isEqualTo("JD_BILL_ID_MISSING");
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM ingestion_record WHERE source_id = 'jd-waimai-new-order'", Long.class))
                .isEqualTo(before);
    }

    @Test
    @DisplayName("非法 Form 返回重试 ACK")
    void illegalFormIsRetryNotSuccess() {
        long before = jdbc.queryForObject(
                "SELECT COUNT(*) FROM ingestion_record WHERE source_id = 'jd-waimai-new-order'", Long.class);
        var result = service.handle("newOrder", JdNewOrderSamples.FORM,
                "not-a-form".getBytes(StandardCharsets.UTF_8));
        assertThat(result.acknowledged()).isFalse();
        assertThat(result.ackBody()).contains("\"code\":\"-10000\"");
        assertThat(result.code()).isEqualTo("JD_FORM_SEGMENT_INVALID");
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM ingestion_record WHERE source_id = 'jd-waimai-new-order'", Long.class))
                .isEqualTo(before);
    }

    @Test
    @DisplayName("重复回调幂等：同一签名只产生 1 条 ingestion_record")
    void repeatedCallbackIsIdempotent() {
        byte[] body = JdNewOrderSamples.signedPlainForm();
        var first = service.handle("newOrder", JdNewOrderSamples.FORM, body);
        track(first.ingestionId());
        var second = service.handle("newOrder", JdNewOrderSamples.FORM, body);
        track(second.ingestionId());

        assertThat(first.acknowledged()).isTrue();
        assertThat(second.acknowledged()).isTrue();
        assertThat(second.duplicate()).isTrue();
        assertThat(second.ingestionId()).isEqualTo(first.ingestionId());
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM ingestion_record WHERE source_id = ? AND source_instance_id = ?",
                Integer.class, "jd-waimai-new-order", JdNewOrderSamples.APP_KEY))
                .isEqualTo(1);
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM ingestion_record WHERE source_id = ? AND source_instance_id = ?",
                Integer.class, "jd-waimai-order-detail-query", JdNewOrderSamples.APP_KEY))
                .isEqualTo(1);
    }

    @Test
    @DisplayName("newOrder 以外的消息明确拒绝，不写 ingestion_record")
    void otherMessageTypesAreRejected() {
        long before = jdbc.queryForObject(
                "SELECT COUNT(*) FROM ingestion_record WHERE source_id = 'jd-waimai-new-order'", Long.class);
        var result = service.handleUnsupported("pushDeliveryStatus", JdNewOrderSamples.FORM,
                JdNewOrderSamples.signedPlainForm());
        assertThat(result.acknowledged()).isFalse();
        assertThat(result.ackBody()).contains("\"code\":\"-10000\"");
        assertThat(result.code()).isEqualTo("JD_MESSAGE_TYPE_UNSUPPORTED:pushDeliveryStatus");
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM ingestion_record WHERE source_id = 'jd-waimai-new-order'", Long.class))
                .isEqualTo(before);
    }

    @Test
    @DisplayName("SYNTHETIC_TEST: AES 密文路径验签成功可进入 Ingestion")
    void encryptedFormIsAccepted() {
        var result = service.handle("newOrder", JdNewOrderSamples.FORM, JdNewOrderSamples.signedEncryptedForm());
        track(result.ingestionId());
        assertThat(result.acknowledged()).isTrue();
        assertThat(result.ingestionId()).isNotBlank();
    }
}
