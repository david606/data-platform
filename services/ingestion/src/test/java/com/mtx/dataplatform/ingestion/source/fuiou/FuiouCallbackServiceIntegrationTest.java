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
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 富友订单推送：验签、ACK、Storage、幂等与 orderType 观察隔离。
 *
 * <p>样本来自 PE-43 脱敏生产 JSON。密钥为测试密钥。证据等级 SYNTHETIC_TEST，
 * 不是真实富友平台验签。</p>
 */
@ActiveProfiles("test")
@SpringBootTest(properties = {
        "ingestion.outbox.publisher.enabled=false",
        "ingestion.fuiou.callback-secret=synthetic-secret-not-from-fuiou",
        "ingestion.fuiou.request-url=/order/store-push",
        "ingestion.fuiou.require-signature=true"
})
class FuiouCallbackServiceIntegrationTest {

    @Autowired private FuiouCallbackService service;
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
        jdbc.update("DELETE FROM ingestion_source_raw_callback WHERE source_id = 'fuiou-order-push'");
    }

    private void track(String ingestionId) {
        if (ingestionId != null) {
            touchedIngestionIds.add(ingestionId);
        }
    }

    @Test
    @DisplayName("SYNTHETIC_TEST: 正确签名通过，ACK 000000 发生在 Ingestion 提交之后")
    void validSignatureIsAcceptedAfterIngestionCommit() {
        var result = service.handle(FuiouOrderPushSamples.JSON, FuiouOrderPushSamples.signed("order-push-01.json"));
        track(result.ingestionId());

        assertThat(result.acknowledged()).isTrue();
        assertThat(result.ackBody()).isEqualTo("{\"resultCode\":\"000000\",\"resultMsg\":\"成功\"}");
        assertThat(result.ingestionId()).isNotBlank();
        assertThat(result.duplicate()).isFalse();
        assertThat(jdbc.queryForObject(
                "SELECT source_id FROM ingestion_record WHERE ingestion_id = ?",
                String.class, result.ingestionId())).isEqualTo("fuiou-order-push");
        assertThat(jdbc.queryForObject(
                "SELECT business_event_type FROM ingestion_record WHERE ingestion_id = ?",
                String.class, result.ingestionId())).isEqualTo("ORDER");
        var evidence = rawCallbacks.find(FuiouOrderPushSamples.ORDER_NO_01, "order-store-push");
        assertThat(evidence.parseStatus()).isEqualTo("INGESTED");
        assertThat(evidence.ingestionId()).isEqualTo(result.ingestionId());
        assertThat(evidence.signatureStatus()).isEqualTo("VERIFIED");
    }

    @Test
    @DisplayName("SYNTHETIC_TEST: 错误签名拒绝，不写 ingestion_record")
    void invalidSignatureDoesNotWriteStorage() {
        byte[] body = FuiouOrderPushSamples.signed("order-push-01.json");
        String tampered = new String(body, StandardCharsets.UTF_8)
                .replaceAll("\"keySign\":\"[0-9a-fA-F]{32}\"", "\"keySign\":\"ffffffffffffffffffffffffffffffff\"");
        long before = jdbc.queryForObject(
                "SELECT COUNT(*) FROM ingestion_record WHERE source_id = 'fuiou-order-push'", Long.class);

        var result = service.handle(FuiouOrderPushSamples.JSON, tampered.getBytes(StandardCharsets.UTF_8));

        assertThat(result.acknowledged()).isFalse();
        assertThat(result.ackBody()).contains("\"resultCode\":\"999999\"");
        assertThat(result.ackBody()).contains("verify sign failed.");
        assertThat(result.code()).isEqualTo("FUIOU_SIGNATURE_INVALID");
        assertThat(result.ingestionId()).isNull();
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM ingestion_record WHERE source_id = 'fuiou-order-push'", Long.class))
                .isEqualTo(before);
        var evidence = rawCallbacks.find(FuiouOrderPushSamples.ORDER_NO_01, "order-store-push");
        assertThat(evidence).isNotNull();
        assertThat(evidence.failureCode()).isEqualTo("FUIOU_SIGNATURE_INVALID");
    }

    @Test
    @DisplayName("重复推送幂等：同一报文只产生 1 条 ingestion_record")
    void repeatedPushIsIdempotent() {
        byte[] body = FuiouOrderPushSamples.signed("order-push-01.json");
        var first = service.handle(FuiouOrderPushSamples.JSON, body);
        track(first.ingestionId());
        var second = service.handle(FuiouOrderPushSamples.JSON, body);
        track(second.ingestionId());

        assertThat(first.acknowledged()).isTrue();
        assertThat(second.acknowledged()).isTrue();
        assertThat(second.duplicate()).isTrue();
        assertThat(second.ingestionId()).isEqualTo(first.ingestionId());
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM ingestion_record WHERE source_id = ? AND source_instance_id = ?",
                Integer.class, "fuiou-order-push", FuiouOrderPushSamples.MCHNT_CD))
                .isEqualTo(1);
    }

    @Test
    @DisplayName("不支持的 pushType 显式失败")
    void unsupportedPushTypeFailsExplicitly() {
        long before = jdbc.queryForObject(
                "SELECT COUNT(*) FROM ingestion_record WHERE source_id = 'fuiou-order-push'", Long.class);
        var result = service.handle(FuiouOrderPushSamples.JSON,
                FuiouOrderPushSamples.signed("order-push-unsupported-push-type.json"));

        assertThat(result.acknowledged()).isFalse();
        assertThat(result.ackBody()).contains("\"resultCode\":\"999999\"");
        assertThat(result.code()).isEqualTo("FUIOU_PUSH_TYPE_UNSUPPORTED:2");
        assertThat(result.ingestionId()).isNull();
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM ingestion_record WHERE source_id = 'fuiou-order-push'", Long.class))
                .isEqualTo(before);
    }

    @Test
    @DisplayName("orderType=01/02/03 各自独立落一行，且不发生语义覆盖")
    void threeOrderTypesLandAsIndependentRawRows() throws Exception {
        var first = service.handle(FuiouOrderPushSamples.JSON, FuiouOrderPushSamples.signed("order-push-01.json"));
        var second = service.handle(FuiouOrderPushSamples.JSON, FuiouOrderPushSamples.signed("order-push-02.json"));
        var third = service.handle(FuiouOrderPushSamples.JSON, FuiouOrderPushSamples.signed("order-push-03.json"));
        track(first.ingestionId());
        track(second.ingestionId());
        track(third.ingestionId());

        assertThat(first.acknowledged()).isTrue();
        assertThat(second.acknowledged()).isTrue();
        assertThat(third.acknowledged()).isTrue();
        assertThat(Set.of(first.ingestionId(), second.ingestionId(), third.ingestionId())).hasSize(3);

        Set<String> types = new LinkedHashSet<>();
        for (String ingestionId : List.of(first.ingestionId(), second.ingestionId(), third.ingestionId())) {
            byte[] stored = jdbc.queryForObject(
                    "SELECT raw_payload FROM ingestion_record WHERE ingestion_id = ?",
                    byte[].class, ingestionId);
            JsonNode node = objectMapper.readTree(stored);
            types.add(node.path("order_type").asText());
            assertThat(node.path("order_type").asText()).isIn("01", "02", "03");
            assertThat(node.path("order_type").asText()).isNotIn("堂食", "外卖", "收银");
            assertThat(node.has("dineIn")).isFalse();
            assertThat(node.path("notifyType").asText()).isEqualTo("order-store-push");
        }
        assertThat(types).containsExactlyInAnyOrder("01", "02", "03");
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM ingestion_record WHERE source_id = 'fuiou-order-push'", Integer.class))
                .isEqualTo(3);
    }
}
