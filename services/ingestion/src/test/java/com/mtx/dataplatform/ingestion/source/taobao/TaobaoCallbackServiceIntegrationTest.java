package com.mtx.dataplatform.ingestion.source.taobao;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 淘宝 217 适配器对真实 MySQL 的端到端验证：原始留存 → 验签 → 映射 → 现有 Ingestion → Outbox。
 *
 * <p><b>验签密钥说明（必须保留）</b>：本类使用合成密钥
 * {@code synthetic-secret-not-from-taobao}，证据等级 {@code SYNTHETIC_TEST}。
 * 真实淘宝平台验签为 {@code UNVERIFIED}。</p>
 */
@ActiveProfiles("test")
@SpringBootTest(properties = {
        "ingestion.outbox.publisher.enabled=false",
        "ingestion.taobao.app-secret=synthetic-secret-not-from-taobao",
        "ingestion.taobao.request-url=/internal/ingestion/taobao/callbacks/order-effective",
        "ingestion.taobao.require-signature=true"
})
class TaobaoCallbackServiceIntegrationTest {

    private static final String SECRET = "synthetic-secret-not-from-taobao";
    private static final String JSON = "application/json; charset=utf-8";

    @Autowired private TaobaoCallbackService service;
    @Autowired private TaobaoRawCallbackRepository rawCallbacks;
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
        jdbc.update("""
                DELETE FROM ingestion_event_outbox WHERE event_id IN (
                    SELECT event_id FROM ingestion_record
                    WHERE source_id IN ('taobao-shangou-order-detail-query','taobao-shangou-refund-food-query'))
                """);
        jdbc.update("DELETE FROM ingestion_record WHERE source_id IN ('taobao-shangou-order-detail-query','taobao-shangou-refund-food-query')");
        jdbc.update("DELETE FROM ingestion_source_raw_callback WHERE source_id IN ('taobao-shangou-order','taobao-shangou-refund-food-query')");
    }

    private void track(String ingestionId) {
        if (ingestionId != null) {
            touchedIngestionIds.add(ingestionId);
        }
    }

    private static byte[] signed217() {
        return TaobaoSignatureVerifierSyntheticTest.signedBody(
                TaobaoCallbackParserTest.unsigned217(), SECRET);
    }

    private static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (Exception exception) {
            throw new IllegalStateException(exception);
        }
    }

    @Test
    @DisplayName("SYNTHETIC_TEST: 正常 217 报文接入成功并返回 {\"message\":\"ok\"}")
    void normal217CallbackIsAccepted() {
        byte[] body = signed217();
        var result = service.handle(JSON, body);
        track(result.ingestionId());

        assertThat(result.acknowledged()).isTrue();
        assertThat(result.ackBody()).isEqualTo("{\"message\":\"ok\"}");
        assertThat(result.code()).isNull();
        assertThat(result.duplicate()).isFalse();
        assertThat(result.ingestionId()).isNotBlank();

        assertThat(jdbc.queryForObject(
                "SELECT source_id FROM ingestion_record WHERE ingestion_id = ?",
                String.class, result.ingestionId())).isEqualTo("taobao-shangou-order");
        assertThat(jdbc.queryForObject(
                "SELECT business_event_type FROM ingestion_record WHERE ingestion_id = ?",
                String.class, result.ingestionId())).isEqualTo("ORDER");
        assertThat(jdbc.queryForObject(
                "SELECT source_event_id FROM ingestion_record WHERE ingestion_id = ?",
                String.class, result.ingestionId())).isEqualTo("8097180360010136914:217:1000");
    }

    @Test
    @DisplayName("原始证据表保存原始字节与 SHA-256，且 signature 值不入库")
    void rawEvidenceKeepsOriginalBytesAndDropsSignature() throws Exception {
        byte[] body = signed217();
        var result = service.handle(JSON, body);
        track(result.ingestionId());

        var evidence = rawCallbacks.find("8097180360010136914", "217");
        assertThat(evidence).isNotNull();
        assertThat(evidence.rawBody()).containsExactly(body);
        assertThat(evidence.bodySha256()).isEqualTo(sha256(body));
        assertThat(evidence.signatureStatus()).isEqualTo("VERIFIED");
        assertThat(evidence.parseStatus()).isEqualTo("INGESTED");
        assertThat(evidence.ingestionId()).isEqualTo(result.ingestionId());
        assertThat(evidence.sourceId()).isEqualTo("taobao-shangou-order");
        assertThat(evidence.sourceInstanceId()).isEqualTo("10001");

        var params = objectMapper.readTree(evidence.formParamsJson());
        assertThat(params.has("signature")).isTrue();
        assertThat(params.path("signature").asText()).isEmpty();
    }

    @Test
    @DisplayName("Ingestion 写入的 JSON 是转换后的平台模型，订单号取 message.id")
    void ingestedPayloadIsPlatformJson() throws Exception {
        byte[] body = signed217();
        var result = service.handle(JSON, body);
        track(result.ingestionId());

        byte[] stored = jdbc.queryForObject(
                "SELECT raw_payload FROM ingestion_record WHERE ingestion_id = ?",
                byte[].class, result.ingestionId());
        var node = objectMapper.readTree(stored);
        assertThat(node.path("notifyType").asText()).isEqualTo("217");
        assertThat(node.path("order_id").asText()).isEqualTo("8097180360010136914");
        assertThat(node.path("signatureStatus").asText()).isEqualTo("VERIFIED");
        assertThat(node.path("structured").path("message").path("id").asText())
                .isEqualTo("8097180360010136914");
        assertThat(jdbc.queryForObject(
                "SELECT content_type FROM ingestion_record WHERE ingestion_id = ?",
                String.class, result.ingestionId())).isEqualTo("application/json");
    }

    @Test
    @DisplayName("SYNTHETIC_TEST: 签名错误返回 400，不产生 Ingestion 记录")
    void tamperedSignatureIsRejectedWithoutIngestionRecord() {
        String unsigned = TaobaoCallbackParserTest.unsigned217();
        byte[] body = (unsigned.substring(0, unsigned.length() - 1)
                + ",\"signature\":\"DEADBEEF\"}").getBytes(StandardCharsets.UTF_8);
        long before = jdbc.queryForObject(
                "SELECT COUNT(*) FROM ingestion_record WHERE source_id = 'taobao-shangou-order'",
                Long.class);

        var result = service.handle(JSON, body);

        assertThat(result.acknowledged()).isFalse();
        assertThat(result.ackBody()).isEqualTo("{\"message\":\"400\"}");
        assertThat(result.code()).isEqualTo("TAOBAO_SIGNATURE_INVALID");
        assertThat(result.ingestionId()).isNull();
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM ingestion_record WHERE source_id = 'taobao-shangou-order'",
                Long.class)).isEqualTo(before);

        var evidence = rawCallbacks.find("8097180360010136914", "217");
        assertThat(evidence).isNotNull();
        assertThat(evidence.signatureStatus()).isEqualTo("REJECTED");
        assertThat(evidence.parseStatus()).isEqualTo("PARSE_FAILED");
        assertThat(evidence.failureCode()).isEqualTo("TAOBAO_SIGNATURE_INVALID");
    }

    @Test
    @DisplayName("幂等：同一报文重复提交只产生 1 条 217 观察和 1 条查询任务")
    void repeatedCallbackIsIdempotent() {
        byte[] body = signed217();
        var first = service.handle(JSON, body);
        track(first.ingestionId());
        var second = service.handle(JSON, body);
        track(second.ingestionId());

        assertThat(first.acknowledged()).isTrue();
        assertThat(second.acknowledged()).isTrue();
        assertThat(second.duplicate()).isTrue();
        assertThat(second.ingestionId()).isEqualTo(first.ingestionId());
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM ingestion_record WHERE source_id = ? AND source_event_id = ?",
                Integer.class, "taobao-shangou-order", "8097180360010136914:217:1000"))
                .isEqualTo(1);
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM ingestion_record WHERE source_id = ? AND source_event_id = ?",
                Integer.class, "taobao-shangou-order-detail-query", "8097180360010136914:217:1000"))
                .isEqualTo(1);
    }

    @Test
    @DisplayName("217 成功入站后产生独立 getOrder 查询任务")
    void accepted217CreatesIndependentQueryTask() throws Exception {
        byte[] body = signed217();
        var result = service.handle(JSON, body);
        track(result.ingestionId());

        String queryIngestionId = jdbc.queryForObject(
                "SELECT ingestion_id FROM ingestion_record WHERE source_id = ? AND source_event_id = ?",
                String.class, "taobao-shangou-order-detail-query", "8097180360010136914:217:1000");
        track(queryIngestionId);
        assertThat(queryIngestionId).isNotEqualTo(result.ingestionId());
        byte[] queryPayload = jdbc.queryForObject(
                "SELECT raw_payload FROM ingestion_record WHERE ingestion_id = ?",
                byte[].class, queryIngestionId);
        var node = objectMapper.readTree(queryPayload);
        assertThat(node.path("queryAction").asText()).isEqualTo("getOrder");
        assertThat(node.path("notifyType").asText()).isEqualTo("217");
        assertThat(node.path("order_id").asText()).isEqualTo("8097180360010136914");
        assertThat(node.path("sourceEventId").asText()).isEqualTo("8097180360010136914:217:1000");
    }

    @Test
    @DisplayName("缺少 message.id 返回 fail.，不 ACK 成功")
    void missingOrderIdIsNotAcknowledged() {
        String unsigned = "{\"type\":217,\"message\":\"{\\\"shopId\\\":\\\"S2\\\"}\","
                + "\"appId\":\"10001\",\"timestamp\":1000,\"requestId\":\"third-217\"}";
        var result = service.handle(JSON,
                TaobaoSignatureVerifierSyntheticTest.signedBody(unsigned, SECRET));

        assertThat(result.acknowledged()).isFalse();
        assertThat(result.ackBody()).isEqualTo("{\"message\":\"fail.\"}");
        assertThat(result.code()).isEqualTo("TAOBAO_ORDER_ID_MISSING");
    }

    @Test
    @DisplayName("SYNTHETIC_TEST: 23/25/33/35/37/39 在有 217 锚点时创建独立退款查询任务")
    void refundNotifyWith217AnchorCreatesQueryTask() throws Exception {
        var observation = service.handle(JSON, signed217());
        track(observation.ingestionId());
        assertThat(observation.acknowledged()).isTrue();

        for (int type : new int[] {23, 25, 33, 35, 37, 39}) {
            var result = service.handle(JSON, TaobaoSignatureVerifierSyntheticTest.signedBody(
                    TaobaoCallbackParserTest.unsignedRefund(type), SECRET));
            track(result.ingestionId());
            assertThat(result.acknowledged()).isTrue();
            assertThat(result.code()).isNull();
            String queryId = jdbc.queryForObject(
                    "SELECT ingestion_id FROM ingestion_record WHERE source_id = ? AND source_event_id = ?",
                    String.class, "taobao-shangou-refund-food-query",
                    "8097180360010136914:" + type + ":2000");
            track(queryId);
            byte[] payload = jdbc.queryForObject(
                    "SELECT raw_payload FROM ingestion_record WHERE ingestion_id = ?",
                    byte[].class, queryId);
            var node = objectMapper.readTree(payload);
            assertThat(node.path("queryAction").asText()).isEqualTo("queryRefundFoodInfos");
            assertThat(node.path("notifyType").asText()).isEqualTo(Integer.toString(type));
            assertThat(node.path("order_id").asText()).isEqualTo("8097180360010136914");
            assertThat(node.path("orderAnchorSourceEventId").asText())
                    .isEqualTo("8097180360010136914:217:1000");
            assertThat(jdbc.queryForObject(
                    "SELECT business_event_type FROM ingestion_record WHERE ingestion_id = ?",
                    String.class, queryId)).isEqualTo("REFUND");
        }
    }

    @Test
    @DisplayName("同一退款通知重复投递不重复创建查询任务")
    void repeatedRefundNotifyIsIdempotent() {
        var observation = service.handle(JSON, signed217());
        track(observation.ingestionId());
        for (int type : new int[] {23, 25, 33}) {
            byte[] body = TaobaoSignatureVerifierSyntheticTest.signedBody(
                    TaobaoCallbackParserTest.unsignedRefund(type), SECRET);
            var first = service.handle(JSON, body);
            track(first.ingestionId());
            var second = service.handle(JSON, body);
            track(second.ingestionId());
            assertThat(first.acknowledged()).isTrue();
            assertThat(second.acknowledged()).isTrue();
            assertThat(second.duplicate()).isTrue();
            assertThat(jdbc.queryForObject(
                    "SELECT COUNT(*) FROM ingestion_record WHERE source_id = ? AND source_event_id = ?",
                    Integer.class, "taobao-shangou-refund-food-query",
                    "8097180360010136914:" + type + ":2000"))
                    .isEqualTo(1);
        }
    }

    @Test
    @DisplayName("无 217 锚点时退款通知 ACK 成功但不创建查询任务")
    void refundNotifyWithout217AcksWithoutQueryTask() {
        for (int type : new int[] {23, 25, 33, 37}) {
            byte[] body = TaobaoSignatureVerifierSyntheticTest.signedBody(
                    TaobaoCallbackParserTest.unsignedRefund(type), SECRET);
            var result = service.handle(JSON, body);
            assertThat(result.acknowledged()).isTrue();
            assertThat(result.ackBody()).isEqualTo("{\"message\":\"ok\"}");
            assertThat(result.code()).isEqualTo("TAOBAO_REFUND_QUERY_SKIPPED_NO_ORDER_ANCHOR");
            assertThat(result.ingestionId()).isNull();
            var evidence = rawCallbacks.find("8097180360010136914", Integer.toString(type));
            assertThat(evidence).isNotNull();
            assertThat(evidence.parseStatus()).isEqualTo("PARSED");
            assertThat(evidence.failureCode()).isEqualTo("TAOBAO_REFUND_QUERY_SKIPPED_NO_ORDER_ANCHOR");
            assertThat(evidence.sourceId()).isEqualTo("taobao-shangou-refund-food-query");
        }
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM ingestion_record WHERE source_id = 'taobao-shangou-refund-food-query'",
                Integer.class)).isEqualTo(0);
    }

    @Test
    @DisplayName("未支持类型 12 不得 ACK 为已接入")
    void unsupportedTypeIsNotAcknowledgedAsAccepted() {
        String unsigned = "{\"type\":12,\"message\":\"{\\\"orderId\\\":\\\"8097180360010136914\\\"}\","
                + "\"appId\":\"10001\",\"timestamp\":2000,\"requestId\":\"third-12\"}";
        var result = service.handle(JSON,
                TaobaoSignatureVerifierSyntheticTest.signedBody(unsigned, SECRET));
        assertThat(result.acknowledged()).isFalse();
        assertThat(result.ackBody()).isEqualTo("{\"message\":\"fail.\"}");
        assertThat(result.code()).isEqualTo("TAOBAO_CALLBACK_TYPE_UNSUPPORTED:12");
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM ingestion_record WHERE source_id = 'taobao-shangou-refund-food-query'",
                Integer.class)).isEqualTo(0);
    }
}
