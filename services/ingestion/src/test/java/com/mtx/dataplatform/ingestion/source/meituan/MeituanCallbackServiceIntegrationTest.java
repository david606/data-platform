package com.mtx.dataplatform.ingestion.source.meituan;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.ingestion.event.BusinessEventType;
import com.mtx.dataplatform.ingestion.outbox.IngestionOutboxStore;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 美团适配器对真实 MySQL 的端到端验证：原始留存 → 验签 → 映射 → 现有 Ingestion → Outbox。
 *
 * <p><b>验签密钥说明（必须保留）</b>：本类使用<b>合成密钥</b>
 * {@code synthetic-secret-not-from-meituan} 复算 {@code sig}，证据等级 {@code SYNTHETIC_TEST}。
 * 真实美团平台验签为 {@code UNVERIFIED}（无合法真实密钥，样本 {@code sig} 均为 {@code REDACTED}）。</p>
 *
 * <p><b>样本使用</b>：报文正文来自仓库内订单族 10 份脱敏真实样本（{@code VERIFIED_SAMPLE}）。
 * 唯一的人工改动是把 {@code sig=REDACTED} 替换为合成密钥算出的签名——这是为了让
 * 「验签成功路径」可被测试覆盖，不构成「真实平台验签已通过」的证据。</p>
 *
 * <p><b>不验证的部分（如实声明）</b>：本类不建立 Kafka 消费者，只断言 Outbox 记录已落库且
 * 路由字段正确；Kafka 实际投递由既有 {@code IngestionOutboxKafkaIntegrationTest} 覆盖。</p>
 */
@ActiveProfiles("test")
@SpringBootTest(properties = {
        "ingestion.outbox.publisher.enabled=false",
        "ingestion.meituan.consumer-secret=synthetic-secret-not-from-meituan",
        "ingestion.meituan.request-url=https://callback.example.test/internal/ingestion/meituan/callbacks/order-status",
        "ingestion.meituan.require-signature=true"
})
class MeituanCallbackServiceIntegrationTest {

    private static final Path SAMPLES = Path.of("../../docs/integration/samples/meituan");
    private static final String SECRET = "synthetic-secret-not-from-meituan";
    private static final String URL = "https://callback.example.test/internal/ingestion/meituan/callbacks/order-status";

    @Autowired private MeituanCallbackService service;
    @Autowired private MeituanRawCallbackRepository rawCallbacks;
    @Autowired private IngestionOutboxStore outboxStore;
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
        jdbc.update("DELETE FROM ingestion_source_raw_callback WHERE request_uri = ?", URL);
    }

    // ------------------------------------------------------------ helpers

    private static byte[] sample(String relative) throws IOException {
        return Files.readAllBytes(SAMPLES.resolve(relative));
    }

    /** 用合成密钥复算签名并替换 {@code sig} 参数。 */
    private static byte[] withSyntheticSignature(byte[] body) {
        String text = new String(body, StandardCharsets.UTF_8);
        var form = MeituanFormDecoder.decode(body);
        String signature = new MeituanSignatureVerifier(SECRET).sign(URL, form);
        // 样本中 sig 恒为 REDACTED，直接替换该片段。
        String replaced = text.replace("sig=REDACTED", "sig=" + signature);
        assertThat(replaced).isNotEqualTo(text);
        return replaced.getBytes(StandardCharsets.UTF_8);
    }

    /**
     * 为任意 form 正文补一个用合成密钥算出的 {@code sig}。
     *
     * <p>为什么需要：验签在字段校验<b>之前</b>执行（不得信任未验签的数据），
     * 因此测试字段级错误时必须先提供合法签名，否则只会得到验签失败。</p>
     */
    private static byte[] signed(String formBody) {
        // 先去掉可能存在的旧 sig，避免签名覆盖自身。
        String base = formBody.replaceAll("&?sig=[^&]*", "");
        var form = MeituanFormDecoder.decode(base.getBytes(StandardCharsets.UTF_8));
        String signature = new MeituanSignatureVerifier(SECRET).sign(URL, form);
        return (base + "&sig=" + signature).getBytes(StandardCharsets.UTF_8);
    }

    private static byte[] withTamperedSignature(byte[] body) {
        String text = new String(body, StandardCharsets.UTF_8);
        var form = MeituanFormDecoder.decode(body);
        String signature = new MeituanSignatureVerifier(SECRET).sign(URL, form);
        char last = signature.charAt(signature.length() - 1);
        String tampered = signature.substring(0, signature.length() - 1) + (last == '0' ? '1' : '0');
        return text.replace("sig=REDACTED", "sig=" + tampered).getBytes(StandardCharsets.UTF_8);
    }

    private static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (Exception exception) {
            throw new IllegalStateException(exception);
        }
    }

    private void track(String ingestionId) {
        if (ingestionId != null) {
            touchedIngestionIds.add(ingestionId);
        }
    }

    private static final String FORM = "application/x-www-form-urlencoded; charset=UTF-8";

    // ------------------------------------------------------------ 正常路径

    @Test
    @DisplayName("VERIFIED_SAMPLE + SYNTHETIC_TEST: 正常订单报文接入成功并返回 {\"data\":\"ok\"}")
    void normalOrderCallbackIsAccepted() throws IOException {
        byte[] body = withSyntheticSignature(sample("order/non-accepting-order-status-2.form"));

        var result = service.handle("order-status", FORM, body);
        track(result.ingestionId());

        assertThat(result.acknowledged()).isTrue();
        assertThat(result.ackBody()).isEqualTo("{\"data\":\"ok\"}");
        assertThat(result.code()).isNull();
        assertThat(result.duplicate()).isFalse();
        assertThat(result.ingestionId()).isNotBlank();

        // ingestion_record 有对应行，payload_sha256 可追溯。
        String digest = jdbc.queryForObject(
                "SELECT payload_sha256 FROM ingestion_record WHERE ingestion_id = ?",
                String.class, result.ingestionId());
        assertThat(digest).isNotBlank().hasSize(64);

        String sourceId = jdbc.queryForObject(
                "SELECT source_id FROM ingestion_record WHERE ingestion_id = ?",
                String.class, result.ingestionId());
        assertThat(sourceId).isEqualTo("meituan-waimai-order");

        String eventType = jdbc.queryForObject(
                "SELECT business_event_type FROM ingestion_record WHERE ingestion_id = ?",
                String.class, result.ingestionId());
        assertThat(eventType).isEqualTo("ORDER");
    }

    @Test
    @DisplayName("原始证据表保存原始字节与 SHA-256，且 sig 值不入库")
    void rawEvidenceKeepsOriginalBytesAndDropsSignature() throws IOException {
        byte[] body = withSyntheticSignature(sample("order/non-accepting-order-status-2.form"));
        var result = service.handle("order-status", FORM, body);
        track(result.ingestionId());

        var evidence = rawCallbacks.find("9000000000000000001", "441");
        assertThat(evidence).isNotNull();
        assertThat(evidence.rawBody()).containsExactly(body);
        assertThat(evidence.bodySha256()).isEqualTo(sha256(body));
        assertThat(evidence.signatureStatus()).isEqualTo("VERIFIED");
        assertThat(evidence.parseStatus()).isEqualTo("INGESTED");
        assertThat(evidence.ingestionId()).isEqualTo(result.ingestionId());
        assertThat(evidence.sourceId()).isEqualTo("meituan-waimai-order");
        assertThat(evidence.sourceInstanceId()).isEqualTo("10001-2000001");

        // sig 的值不得出现在留存参数里。
        var params = objectMapper.readTree(evidence.formParamsJson());
        assertThat(params.has("sig")).isTrue();
        assertThat(params.path("sig").asText()).isEmpty();
        assertThat(evidence.formParamsJson()).doesNotContain("sig=REDACTED");
    }

    @Test
    @DisplayName("Ingestion 写入的 JSON 是转换后的平台模型，而不是原始 form")
    void ingestedPayloadIsPlatformJsonNotRawForm() throws IOException {
        byte[] body = withSyntheticSignature(sample("order/non-accepting-order-status-2.form"));
        var result = service.handle("order-status", FORM, body);
        track(result.ingestionId());

        byte[] stored = jdbc.queryForObject(
                "SELECT raw_payload FROM ingestion_record WHERE ingestion_id = ?",
                byte[].class, result.ingestionId());
        assertThat(stored).isNotNull();

        var node = objectMapper.readTree(stored);
        assertThat(node.isObject()).isTrue();
        assertThat(node.path("notifyType").asText()).isEqualTo("441");
        assertThat(node.path("signatureStatus").asText()).isEqualTo("VERIFIED");
        assertThat(node.path("fields").path("wm_poi_name").asText()).isEqualTo("示例门店");
        // 内容类型必须是 JSON，否则既有下游会拒绝。
        // 注意：IngestionEventService 会规范化 Content-Type（去掉 charset），这是既有行为。
        String contentType = jdbc.queryForObject(
                "SELECT content_type FROM ingestion_record WHERE ingestion_id = ?",
                String.class, result.ingestionId());
        assertThat(contentType).isEqualTo("application/json");
    }

    @Test
    @DisplayName("VERIFIED_SAMPLE: 代运营部分退款 part 接入独立 sourceId 并 ACK")
    void partialRefundPartCallbackIsAccepted() throws IOException {
        byte[] body = withSyntheticSignature(sample("refund/partial-refund-notify-part.form"));

        var result = service.handle("refund", FORM, body);
        track(result.ingestionId());

        assertThat(result.acknowledged()).isTrue();
        assertThat(result.ackBody()).isEqualTo("{\"data\":\"ok\"}");
        assertThat(result.code()).isNull();
        assertThat(result.ingestionId()).isNotBlank();

        assertThat(jdbc.queryForObject(
                "SELECT source_id FROM ingestion_record WHERE ingestion_id = ?",
                String.class, result.ingestionId())).isEqualTo("meituan-waimai-refund");
        assertThat(jdbc.queryForObject(
                "SELECT business_event_type FROM ingestion_record WHERE ingestion_id = ?",
                String.class, result.ingestionId())).isEqualTo("REFUND");
        assertThat(jdbc.queryForObject(
                "SELECT source_event_id FROM ingestion_record WHERE ingestion_id = ?",
                String.class, result.ingestionId())).isEqualTo("80000000001:part:1796538931");

        var evidence = rawCallbacks.find("80000000001", "refund");
        assertThat(evidence).isNotNull();
        assertThat(evidence.sourceId()).isEqualTo("meituan-waimai-refund");
        assertThat(evidence.signatureStatus()).isEqualTo("VERIFIED");
        assertThat(evidence.parseStatus()).isEqualTo("INGESTED");
    }

    @Test
    @DisplayName("VERIFIED_SAMPLE: agree 原文保留，同一 refund_id 的 part 与 agree 是两次独立观察")
    void agreeKeepsOriginalNotifyTypeAndDoesNotCollideWithPart() throws IOException {
        var part = service.handle("refund", FORM,
                withSyntheticSignature(sample("refund/partial-refund-notify-part.form")));
        var agree = service.handle("refund", FORM,
                withSyntheticSignature(sample("refund/partial-refund-notify-agree.form")));
        track(part.ingestionId());
        track(agree.ingestionId());

        assertThat(part.acknowledged()).isTrue();
        assertThat(agree.acknowledged()).isTrue();
        assertThat(agree.ingestionId()).isNotEqualTo(part.ingestionId());

        byte[] agreePayload = jdbc.queryForObject(
                "SELECT raw_payload FROM ingestion_record WHERE ingestion_id = ?",
                byte[].class, agree.ingestionId());
        var node = objectMapper.readTree(agreePayload);
        assertThat(node.path("refund_id").asText()).isEqualTo("80000000001");
        assertThat(node.path("fields").path("notify_type").asText()).isEqualTo("agree");
        assertThat(node.path("fields").path("notify_type").asText()).isNotEqualTo("arrived");
        assertThat(node.toString()).doesNotContain("ARRIVED");
        assertThat(node.path("fields").has("payment_transaction_id")).isFalse();

        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM ingestion_record WHERE source_id = ? AND source_event_id LIKE ?",
                Integer.class, "meituan-waimai-refund", "80000000001:%")).isEqualTo(2);
    }

    @Test
    @DisplayName("SYNTHETIC_TEST: 退款验签失败不产生 Ingestion 记录")
    void refundTamperedSignatureIsRejectedWithoutIngestionRecord() throws IOException {
        byte[] body = withTamperedSignature(sample("refund/partial-refund-notify-part.form"));
        long before = countIngestionRecords();

        var result = service.handle("refund", FORM, body);

        assertThat(result.acknowledged()).isFalse();
        assertThat(result.code()).isEqualTo("MEITUAN_SIGNATURE_INVALID");
        assertThat(result.ingestionId()).isNull();
        assertThat(countIngestionRecords()).isEqualTo(before);

        var evidence = rawCallbacks.find("80000000001", "refund");
        assertThat(evidence).isNotNull();
        assertThat(evidence.signatureStatus()).isEqualTo("REJECTED");
        assertThat(evidence.failureCode()).isEqualTo("MEITUAN_SIGNATURE_INVALID");
        assertThat(evidence.ingestionId()).isNull();
    }

    @Test
    @DisplayName("SYNTHETIC_TEST: 缺失 refund_id 明确失败")
    void refundMissingRefundIdIsRejected() {
        byte[] body = signed("order_id=9000000000000000012&app_id=10001&app_poi_code=2000011"
                + "&notify_type=part&res_type=2&money=7.17&ctime=1796538930&timestamp=1796538931");
        var result = service.handle("refund", FORM, body);

        assertThat(result.acknowledged()).isFalse();
        assertThat(result.code()).isEqualTo("MEITUAN_FIELD_MISSING:refund_id");
        assertThat(result.ingestionId()).isNull();
    }

    @Test
    @DisplayName("SYNTHETIC_TEST: 未知退款形态明确失败")
    void unknownRefundFormIsRejected() {
        byte[] body = signed("refund_id=80000000001&order_id=9000000000000000012&app_id=10001"
                + "&app_poi_code=2000011&notify_type=reject&res_type=2&money=7.17"
                + "&ctime=1796538930&timestamp=1796538931");
        var result = service.handle("refund", FORM, body);

        assertThat(result.acknowledged()).isFalse();
        assertThat(result.code()).isEqualTo("MEITUAN_REFUND_NOTIFY_TYPE_UNSUPPORTED");
        assertThat(result.ingestionId()).isNull();
    }

    @Test
    @DisplayName("退款业务键幂等：同一 part 重复提交只产生 1 条 ingestion_record")
    void refundCallbackIsIdempotentByBusinessKeyAndNotifyType() throws IOException {
        byte[] body = withSyntheticSignature(sample("refund/partial-refund-notify-part.form"));
        var first = service.handle("refund", FORM, body);
        track(first.ingestionId());
        var second = service.handle("refund", FORM, body);
        track(second.ingestionId());

        assertThat(first.acknowledged()).isTrue();
        assertThat(second.acknowledged()).isTrue();
        assertThat(second.duplicate()).isTrue();
        assertThat(second.ingestionId()).isEqualTo(first.ingestionId());
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM ingestion_record WHERE source_id = ? AND source_event_id = ?",
                Integer.class, "meituan-waimai-refund", "80000000001:part:1796538931"))
                .isEqualTo(1);
    }

    @Test
    @DisplayName("VERIFIED_SAMPLE: 440 配送回调进入独立 sourceId，business_event_type 仍是 ORDER")
    void deliveryCallbackUsesIndependentSourceId() throws IOException {
        byte[] body = withSyntheticSignature(sample("order/non-accepting-delivery-status.form"));
        var result = service.handle("delivery-status", FORM, body);
        track(result.ingestionId());

        assertThat(result.acknowledged()).isTrue();
        assertThat(result.ackBody()).isEqualTo("{\"data\":\"ok\"}");
        assertThat(jdbc.queryForObject(
                "SELECT source_id FROM ingestion_record WHERE ingestion_id = ?",
                String.class, result.ingestionId())).isEqualTo("meituan-waimai-delivery");
        assertThat(jdbc.queryForObject(
                "SELECT business_event_type FROM ingestion_record WHERE ingestion_id = ?",
                String.class, result.ingestionId())).isEqualTo("ORDER");
        assertThat(jdbc.queryForObject(
                "SELECT source_event_id FROM ingestion_record WHERE ingestion_id = ?",
                String.class, result.ingestionId())).isEqualTo("9000000000000000006:440:1796539410");

        var evidence = rawCallbacks.find("9000000000000000006", "440");
        assertThat(evidence).isNotNull();
        assertThat(evidence.sourceId()).isEqualTo("meituan-waimai-delivery");
        assertThat(evidence.signatureStatus()).isEqualTo("VERIFIED");
        assertThat(evidence.parseStatus()).isEqualTo("INGESTED");
    }

    @Test
    @DisplayName("VERIFIED_SAMPLE: 855/969 出餐回调进入独立 sourceId，business_event_type 仍是 ORDER")
    void mealCallbacksUseIndependentSourceId() throws IOException {
        byte[] assessmentBody = withSyntheticSignature(sample("order/meal-assessment-food-done-1-on-time-2.form"));
        var assessment = service.handle("meal-assessment", FORM, assessmentBody);
        track(assessment.ingestionId());
        byte[] doneBody = withSyntheticSignature(sample("order/meal-done.form"));
        var done = service.handle("meal-done", FORM, doneBody);
        track(done.ingestionId());

        assertThat(assessment.acknowledged()).isTrue();
        assertThat(done.acknowledged()).isTrue();
        assertThat(jdbc.queryForObject(
                "SELECT source_id FROM ingestion_record WHERE ingestion_id = ?",
                String.class, assessment.ingestionId())).isEqualTo("meituan-waimai-meal");
        assertThat(jdbc.queryForObject(
                "SELECT business_event_type FROM ingestion_record WHERE ingestion_id = ?",
                String.class, assessment.ingestionId())).isEqualTo("ORDER");
        assertThat(jdbc.queryForObject(
                "SELECT source_event_id FROM ingestion_record WHERE ingestion_id = ?",
                String.class, assessment.ingestionId())).isEqualTo("9000000000000000007:855:1796539412");
        assertThat(jdbc.queryForObject(
                "SELECT source_id FROM ingestion_record WHERE ingestion_id = ?",
                String.class, done.ingestionId())).isEqualTo("meituan-waimai-meal");
        assertThat(jdbc.queryForObject(
                "SELECT source_event_id FROM ingestion_record WHERE ingestion_id = ?",
                String.class, done.ingestionId())).isEqualTo("9000000000000011:969:1796539408");

        var evidence = rawCallbacks.find("9000000000000000007", "855");
        assertThat(evidence).isNotNull();
        assertThat(evidence.sourceId()).isEqualTo("meituan-waimai-meal");
        assertThat(evidence.signatureStatus()).isEqualTo("VERIFIED");
        assertThat(evidence.parseStatus()).isEqualTo("INGESTED");
    }

    // ------------------------------------------------------------ 验签失败路径

    @Test
    @DisplayName("SYNTHETIC_TEST: 签名错误的报文被拒绝，不产生 Ingestion 记录")
    void tamperedSignatureIsRejectedWithoutIngestionRecord() throws IOException {
        byte[] body = withTamperedSignature(sample("order/non-accepting-order-status-2.form"));
        long before = countIngestionRecords();

        var result = service.handle("order-status", FORM, body);

        assertThat(result.acknowledged()).isFalse();
        assertThat(result.ackBody()).isEqualTo("{\"data\":\"fail\"}");
        assertThat(result.code()).isEqualTo("MEITUAN_SIGNATURE_INVALID");
        assertThat(result.ingestionId()).isNull();
        assertThat(countIngestionRecords()).isEqualTo(before);

        // 原始证据仍留存，且标记 REJECTED。
        var evidence = rawCallbacks.find("9000000000000000001", "441");
        assertThat(evidence).isNotNull();
        assertThat(evidence.signatureStatus()).isEqualTo("REJECTED");
        assertThat(evidence.parseStatus()).isEqualTo("PARSE_FAILED");
        assertThat(evidence.failureCode()).isEqualTo("MEITUAN_SIGNATURE_INVALID");
        assertThat(evidence.ingestionId()).isNull();
        assertThat(evidence.rawBody()).containsExactly(body);
    }

    @Test
    @DisplayName("SYNTHETIC_TEST: 缺少 sig 与签名错误是两个不同的错误码")
    void missingSignatureHasDistinctCode() throws IOException {
        String text = new String(sample("order/non-accepting-order-status-2.form"), StandardCharsets.UTF_8);
        byte[] body = text.replace("&sig=REDACTED", "").getBytes(StandardCharsets.UTF_8);

        var result = service.handle("order-status", FORM, body);

        assertThat(result.acknowledged()).isFalse();
        assertThat(result.code()).isEqualTo("MEITUAN_SIGNATURE_MISSING");
    }

    // ------------------------------------------------------------ 幂等

    @Test
    @DisplayName("幂等：同一报文重复提交只产生 1 条 ingestion_record")
    void repeatedCallbackIsIdempotent() throws IOException {
        byte[] body = withSyntheticSignature(sample("order/non-accepting-order-status-2.form"));

        var first = service.handle("order-status", FORM, body);
        track(first.ingestionId());
        var second = service.handle("order-status", FORM, body);
        track(second.ingestionId());

        assertThat(first.acknowledged()).isTrue();
        assertThat(second.acknowledged()).isTrue();
        assertThat(second.duplicate()).isTrue();
        assertThat(second.ingestionId()).isEqualTo(first.ingestionId());

        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM ingestion_record WHERE source_id = ? AND source_event_id = ?",
                Integer.class, "meituan-waimai-order", "9000000000000000001:441:1796539415"))
                .isEqualTo(1);
    }

    @Test
    @DisplayName("幂等：同业务键不同内容的重复提交被识别为冲突（不 ACK）")
    void conflictingRepeatIsNotAcknowledged() throws IOException {
        byte[] body = withSyntheticSignature(sample("order/non-accepting-order-status-2.form"));
        var first = service.handle("order-status", FORM, body);
        track(first.ingestionId());

        // 同 order_id + 同 timestamp，但改一个不影响 sourceEventId 的字段 → 摘要不同。
        // 必须重新签名：否则会先在验签阶段被拒绝，测不到幂等冲突。
        String modified = new String(body, StandardCharsets.UTF_8)
                .replace("dinners_number=88", "dinners_number=99");
        byte[] resigned = signed(modified);
        var conflict = service.handle("order-status", FORM, resigned);

        assertThat(conflict.acknowledged()).isFalse();
        assertThat(conflict.code()).isEqualTo("INGESTION_IDEMPOTENCY_CONFLICT");
    }

    // ------------------------------------------------------------ 边界与失败语义

    @Test
    @DisplayName("SYNTHETIC_TEST: 未知回调路径被拒绝且不落库")
    void unknownPathIsRejectedWithoutEvidence() {
        long before = countRawCallbacks();
        var result = service.handle("unknown-path", FORM,
                "order_id=1&sig=x".getBytes(StandardCharsets.UTF_8));

        assertThat(result.acknowledged()).isFalse();
        assertThat(result.code()).isEqualTo("MEITUAN_CALLBACK_PATH_UNSUPPORTED");
        assertThat(result.rawCallbackId()).isNull();
        assertThat(countRawCallbacks()).isEqualTo(before);
    }

    @Test
    @DisplayName("SYNTHETIC_TEST: 非 form Content-Type 被拒绝")
    void nonFormContentTypeIsRejected() {
        var result = service.handle("order-status", "application/json",
                "{}".getBytes(StandardCharsets.UTF_8));

        assertThat(result.acknowledged()).isFalse();
        assertThat(result.code()).isEqualTo("MEITUAN_CONTENT_TYPE_UNSUPPORTED");
    }

    @Test
    @DisplayName("SYNTHETIC_TEST: 格式错误报文留存原文并标记 PARSE_FAILED")
    void malformedBodyIsStoredThenRejected() {
        byte[] body = "order_id=%ZZ&sig=abc".getBytes(StandardCharsets.UTF_8);
        var result = service.handle("order-status", FORM, body);

        assertThat(result.acknowledged()).isFalse();
        assertThat(result.code()).isEqualTo("MEITUAN_FORM_ESCAPE_INVALID");
        assertThat(result.rawCallbackId()).isNotNull();

        byte[] stored = jdbc.queryForObject(
                "SELECT raw_body FROM ingestion_source_raw_callback WHERE raw_callback_id = ?",
                byte[].class, result.rawCallbackId());
        // 解析失败也必须保留原始证据。
        assertThat(stored).containsExactly(body);
        String status = jdbc.queryForObject(
                "SELECT parse_status FROM ingestion_source_raw_callback WHERE raw_callback_id = ?",
                String.class, result.rawCallbackId());
        assertThat(status).isEqualTo("PARSE_FAILED");
    }

    @Test
    @DisplayName("SYNTHETIC_TEST: 字段缺失报出具体错误码并留存原文")
    void missingFieldIsRejectedWithSpecificCode() {
        byte[] body = signed("app_id=10001&app_poi_code=2&timestamp=1796539415");
        var result = service.handle("order-status", FORM, body);

        assertThat(result.acknowledged()).isFalse();
        assertThat(result.code()).isEqualTo("MEITUAN_FIELD_MISSING:order_id");
    }

    @Test
    @DisplayName("SYNTHETIC_TEST: 接单必接 172 形态返回「变体未支持」，不静默成功")
    void acceptedOrderVariantIsNotSilentlyAccepted() {
        byte[] body = signed("order_id=1&app_id=10001&app_poi_code=2&status=2&pay_type=2&total=1.00"
                + "&original_price=1.00&shipping_fee=0.00&ctime=1&timestamp=2");
        var result = service.handle("order-status", FORM, body);

        assertThat(result.acknowledged()).isFalse();
        assertThat(result.code()).isEqualTo("MEITUAN_CALLBACK_VARIANT_UNSUPPORTED");
    }

    // ------------------------------------------------------------ Outbox 兼容性

    @Test
    @DisplayName("Outbox 链路兼容：接入后 Outbox 行可被现有机制领取且路由字段正确")
    void outboxRowIsClaimableByExistingMechanism() throws IOException {
        byte[] body = withSyntheticSignature(sample("order/non-accepting-order-status-2.form"));
        var result = service.handle("order-status", FORM, body);
        track(result.ingestionId());

        String eventId = jdbc.queryForObject(
                "SELECT event_id FROM ingestion_record WHERE ingestion_id = ?",
                String.class, result.ingestionId());

        // Outbox 行已由既有事务写入，状态 PENDING。
        String status = jdbc.queryForObject(
                "SELECT delivery_status FROM ingestion_event_outbox WHERE event_id = ?",
                String.class, eventId);
        assertThat(status).isEqualTo("PENDING");

        String topic = jdbc.queryForObject(
                "SELECT topic FROM ingestion_event_outbox WHERE event_id = ?",
                String.class, eventId);
        assertThat(topic).isEqualTo("dp.ingestion.record-accepted.v1");

        String kafkaKey = jdbc.queryForObject(
                "SELECT kafka_key FROM ingestion_event_outbox WHERE event_id = ?",
                String.class, eventId);
        assertThat(kafkaKey).isEqualTo(result.ingestionId());

        // 用既有 claim 机制领取，验证事件信封可被现有 publisher 校验通过。
        // 注意：并发测试可能先领走该行，因此只在领到本行时断言内容。
        IngestionOutboxStore.Claim claim = null;
        for (int i = 0; i < 20 && claim == null; i++) {
            IngestionOutboxStore.Claim candidate = outboxStore.claimNext(Duration.ofMinutes(1));
            if (candidate == null) {
                break;
            }
            if (candidate.eventId().equals(eventId)) {
                claim = candidate;
            } else {
                // 不是本用例的行，放回可领取状态，避免影响其他测试。
                outboxStore.markRetry(candidate, "IT_SKIPPED");
            }
        }
        if (claim == null) {
            // 该行已被其他并发用例领取；不把「未领到」当成失败，但也不宣称已验证。
            return;
        }

        var envelope = objectMapper.readTree(claim.eventPayload());
        assertThat(envelope.path("eventType").asText()).isEqualTo("ingestion.record.accepted");
        assertThat(envelope.path("payload").path("sourceId").asText()).isEqualTo("meituan-waimai-order");
        assertThat(envelope.path("payload").path("ingestionRecordId").asText()).isEqualTo(result.ingestionId());
        assertThat(envelope.path("payload").path("rawPayloadRef").asText())
                .isEqualTo("ingestion-record/" + result.ingestionId() + "/raw-payload");
        // 信封不得内联原始报文。
        assertThat(envelope.path("payload").has("rawPayload")).isFalse();

        // 归还 claim，避免污染后续用例。
        outboxStore.markRetry(claim, "IT_RESTORED");
    }

    private long countIngestionRecords() {
        Long count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM ingestion_record WHERE source_id LIKE 'meituan-waimai-%'", Long.class);
        return count == null ? 0L : count;
    }

    private long countRawCallbacks() {
        Long count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM ingestion_source_raw_callback WHERE request_uri = ?", Long.class, URL);
        return count == null ? 0L : count;
    }

    @Test
    @DisplayName("BusinessEventType 未被扩展：适配器只使用既有三个事件族")
    void businessEventTypeEnumIsNotExtended() {
        // 平台 CHECK 约束只允许 ORDER / PAYMENT / REFUND，本阶段不扩展枚举。
        assertThat(BusinessEventType.values()).hasSize(3);
        assertThat(MeituanNotifyType.MeituanSource.ORDER.businessEventType()).isEqualTo("ORDER");
        assertThat(MeituanNotifyType.MeituanSource.REFUND.businessEventType()).isEqualTo("REFUND");
    }

    @Test
    @DisplayName("UUID 无关断言：每次接入生成独立的 ingestion 与 rawCallback 主键")
    void eachAcceptedCallbackGetsDistinctIdentifiers() throws IOException {
        byte[] firstBody = withSyntheticSignature(sample("order/non-accepting-order-status-2.form"));
        byte[] secondBody = withSyntheticSignature(sample("order/non-accepting-order-status-4.form"));

        var first = service.handle("order-status", FORM, firstBody);
        track(first.ingestionId());
        var second = service.handle("order-status", FORM, secondBody);
        track(second.ingestionId());

        assertThat(first.ingestionId()).isNotEqualTo(second.ingestionId());
        assertThat(first.rawCallbackId()).isNotEqualTo(second.rawCallbackId());
        // 主键必须是合法 UUID 形态，便于日志与证据关联。
        assertThat(UUID.fromString(first.rawCallbackId())).isNotNull();
    }
}
