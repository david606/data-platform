package com.mtx.dataplatform.ingestion.source.meituan;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 回调类型识别、必要字段校验与 form → 平台 JSON 映射的验证。
 *
 * <p>证据等级：{@code VERIFIED_SAMPLE}（真实脱敏样本）与 {@code SYNTHETIC_TEST}（构造边界）。
 * 本类不使用任何合成报文声称「真实协议已验证」。</p>
 */
class MeituanEventMapperTest {

    private static final Path SAMPLES = Path.of("../../docs/integration/samples/meituan");
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final MeituanEventMapper MAPPER = new MeituanEventMapper(JSON);

    private static byte[] sample(String relative) throws IOException {
        return Files.readAllBytes(SAMPLES.resolve(relative));
    }

    private static MeituanFormDecoder.DecodedForm form(String relative) throws IOException {
        return MeituanFormDecoder.decode(sample(relative));
    }

    // ---------------------------------------------------------------- 类型识别

    @Test
    @DisplayName("未知回调路径明确失败，不做模糊匹配")
    void unknownPathSegmentIsRejected() {
        assertThatThrownBy(() -> MeituanNotifyType.fromPathSegment("unknown"))
                .isInstanceOf(MeituanProtocolException.class)
                .hasMessage("MEITUAN_CALLBACK_PATH_UNSUPPORTED");
        assertThatThrownBy(() -> MeituanNotifyType.fromPathSegment(""))
                .isInstanceOf(MeituanProtocolException.class)
                .hasMessage("MEITUAN_CALLBACK_PATH_UNSUPPORTED");
        assertThatThrownBy(() -> MeituanNotifyType.fromPathSegment(null))
                .isInstanceOf(MeituanProtocolException.class)
                .hasMessage("MEITUAN_CALLBACK_PATH_UNSUPPORTED");
    }

    @Test
    @DisplayName("sourceId 按业务族分离：440 配送独立，855/969 出餐独立")
    void sourceIdsAreSeparatedByBusinessFamily() {
        assertThat(MeituanNotifyType.ORDER_STATUS.source().sourceId()).isEqualTo("meituan-waimai-order");
        assertThat(MeituanNotifyType.DELIVERY_STATUS.source().sourceId()).isEqualTo("meituan-waimai-delivery");
        assertThat(MeituanNotifyType.MEAL_ASSESSMENT.source().sourceId()).isEqualTo("meituan-waimai-meal");
        assertThat(MeituanNotifyType.MEAL_DONE.source().sourceId()).isEqualTo("meituan-waimai-meal");

        // 一个 sourceId 只能对应一个 taskType，因此事件族必须区分。
        assertThat(MeituanNotifyType.ORDER_STATUS.source().businessEventType()).isEqualTo("ORDER");
        assertThat(MeituanNotifyType.DELIVERY_STATUS.source().businessEventType()).isEqualTo("ORDER");
        assertThat(MeituanNotifyType.MEAL_ASSESSMENT.source().businessEventType()).isEqualTo("ORDER");
        assertThat(MeituanNotifyType.MEAL_DONE.source().businessEventType()).isEqualTo("ORDER");
        assertThat(MeituanNotifyType.PARTIAL_REFUND.source().sourceId()).isEqualTo("meituan-waimai-refund");
        assertThat(MeituanNotifyType.PARTIAL_REFUND.source().businessEventType()).isEqualTo("REFUND");
    }

    @Test
    @DisplayName("配送回调路径识别为独立 sourceId，不并入订单族")
    void deliveryPathIsRecognizedAsIndependentSource() {
        assertThat(MeituanNotifyType.fromPathSegment("delivery-status"))
                .isEqualTo(MeituanNotifyType.DELIVERY_STATUS);
        assertThat(MeituanNotifyType.DELIVERY_STATUS.source().sourceId())
                .isNotEqualTo(MeituanNotifyType.ORDER_STATUS.source().sourceId());
        assertThat(MeituanNotifyType.DELIVERY_STATUS.source().businessEventType()).isEqualTo("ORDER");
    }

    @Test
    @DisplayName("出餐回调路径识别为独立 sourceId，855 与 969 共用但官方编号进入幂等键")
    void mealPathIsRecognizedAsIndependentSource() throws IOException {
        assertThat(MeituanNotifyType.fromPathSegment("meal-assessment"))
                .isEqualTo(MeituanNotifyType.MEAL_ASSESSMENT);
        assertThat(MeituanNotifyType.fromPathSegment("meal-done"))
                .isEqualTo(MeituanNotifyType.MEAL_DONE);
        assertThat(MeituanNotifyType.MEAL_ASSESSMENT.source().sourceId())
                .isEqualTo(MeituanNotifyType.MEAL_DONE.source().sourceId())
                .isEqualTo("meituan-waimai-meal");
        assertThat(MeituanNotifyType.MEAL_ASSESSMENT.source().sourceId())
                .isNotEqualTo(MeituanNotifyType.ORDER_STATUS.source().sourceId());

        String assessmentId = MeituanEventMapper.sourceEventId(
                MeituanNotifyType.MEAL_ASSESSMENT, form("order/meal-assessment-food-done-1-on-time-2.form"));
        String doneId = MeituanEventMapper.sourceEventId(
                MeituanNotifyType.MEAL_DONE, form("order/meal-done.form"));
        assertThat(assessmentId).isEqualTo("9000000000000000007:855:1796539412");
        assertThat(doneId).isEqualTo("9000000000000011:969:1796539408");
        assertThat(assessmentId).doesNotContain(":969:");
        assertThat(doneId).doesNotContain(":855:");
    }

    @Test
    @DisplayName("退款回调路径识别为独立 sourceId，不并入订单族")
    void refundPathIsRecognizedAsIndependentSource() {
        assertThat(MeituanNotifyType.fromPathSegment("refund")).isEqualTo(MeituanNotifyType.PARTIAL_REFUND);
        assertThat(MeituanNotifyType.PARTIAL_REFUND.source().sourceId())
                .isNotEqualTo(MeituanNotifyType.ORDER_STATUS.source().sourceId());
    }

    // ---------------------------------------------------------------- 字段校验

    @Test
    @DisplayName("VERIFIED_SAMPLE: 10 份订单族样本全部通过各自类型的字段校验")
    void allSamplesPassTheirFieldValidation() throws IOException {
        MeituanNotifyType.fromPathSegment("order-status").requireFields(form("order/non-accepting-order-status-2.form"));
        MeituanNotifyType.fromPathSegment("order-status").requireFields(form("order/non-accepting-order-status-4.form"));
        MeituanNotifyType.fromPathSegment("order-status").requireFields(form("order/non-accepting-order-status-8.form"));
        MeituanNotifyType.fromPathSegment("order-status").requireFields(form("order/non-accepting-order-status-9.form"));
        MeituanNotifyType.fromPathSegment("delivery-status").requireFields(form("order/non-accepting-delivery-status.form"));
        MeituanNotifyType.fromPathSegment("meal-assessment").requireFields(form("order/meal-assessment-food-done-1-on-time-2.form"));
        MeituanNotifyType.fromPathSegment("meal-assessment").requireFields(form("order/meal-assessment-food-done-2-on-time-0.form"));
        MeituanNotifyType.fromPathSegment("meal-assessment").requireFields(form("order/meal-assessment-food-done-2-on-time-1.form"));
        MeituanNotifyType.fromPathSegment("meal-assessment").requireFields(form("order/meal-assessment-food-done-3-on-time-2.form"));
        MeituanNotifyType.fromPathSegment("meal-done").requireFields(form("order/meal-done.form"));
        MeituanNotifyType.fromPathSegment("refund").requireFields(form("refund/partial-refund-notify-part.form"));
        MeituanNotifyType.fromPathSegment("refund").requireFields(form("refund/partial-refund-notify-agree.form"));
    }

    @Test
    @DisplayName("SYNTHETIC_TEST: 未知退款形态明确失败，不映射成 agree 或到账")
    void unknownRefundNotifyTypeIsRejected() {
        var reject = MeituanFormDecoder.decode(
                ("refund_id=80000000001&order_id=1&app_id=10001&app_poi_code=2"
                        + "&notify_type=reject&res_type=2&money=1.00&ctime=1&timestamp=2")
                        .getBytes(StandardCharsets.UTF_8));
        assertThatThrownBy(() -> MeituanNotifyType.PARTIAL_REFUND.requireFields(reject))
                .isInstanceOf(MeituanProtocolException.class)
                .hasMessage("MEITUAN_REFUND_NOTIFY_TYPE_UNSUPPORTED");

        var cancel = MeituanFormDecoder.decode(
                ("refund_id=80000000001&order_id=1&app_id=10001&app_poi_code=2"
                        + "&notify_type=cancelRefund&res_type=2&money=1.00&ctime=1&timestamp=2")
                        .getBytes(StandardCharsets.UTF_8));
        assertThatThrownBy(() -> MeituanNotifyType.PARTIAL_REFUND.requireFields(cancel))
                .isInstanceOf(MeituanProtocolException.class)
                .hasMessage("MEITUAN_REFUND_NOTIFY_TYPE_UNSUPPORTED");
    }

    @Test
    @DisplayName("SYNTHETIC_TEST: 缺失 refund_id 明确失败")
    void missingRefundIdIsRejected() {
        var missing = MeituanFormDecoder.decode(
                ("order_id=1&app_id=10001&app_poi_code=2&notify_type=part"
                        + "&res_type=2&money=1.00&ctime=1&timestamp=2")
                        .getBytes(StandardCharsets.UTF_8));
        assertThatThrownBy(() -> MeituanNotifyType.PARTIAL_REFUND.requireFields(missing))
                .isInstanceOf(MeituanProtocolException.class)
                .hasMessage("MEITUAN_FIELD_MISSING:refund_id");
    }

    @Test
    @DisplayName("SYNTHETIC_TEST: 缺失必要字段报出具体字段名")
    void missingRequiredFieldNamesTheField() {
        var incomplete = MeituanFormDecoder.decode(
                "order_id=1&app_id=10001&app_poi_code=2&timestamp=1796539415".getBytes(StandardCharsets.UTF_8));

        assertThatThrownBy(() -> MeituanNotifyType.ORDER_STATUS.requireFields(incomplete))
                .isInstanceOf(MeituanProtocolException.class)
                .hasMessage("MEITUAN_FIELD_MISSING:status");
    }

    @Test
    @DisplayName("SYNTHETIC_TEST: 配送回调缺失 time 明确失败")
    void deliveryMissingTimeIsRejected() {
        var missing = MeituanFormDecoder.decode(
                ("order_id=1&app_id=10001&app_poi_code=2&logistics_status=20&timestamp=1")
                        .getBytes(StandardCharsets.UTF_8));
        assertThatThrownBy(() -> MeituanNotifyType.DELIVERY_STATUS.requireFields(missing))
                .isInstanceOf(MeituanProtocolException.class)
                .hasMessage("MEITUAN_FIELD_MISSING:time");
    }

    @Test
    @DisplayName("SYNTHETIC_TEST: 类型不匹配报出具体字段名")
    void typeMismatchNamesTheField() {
        var badStatus = MeituanFormDecoder.decode((
                "order_id=1&app_id=10001&app_poi_code=2&status=abc&payType=2&total=1.00"
                        + "&originalPrice=1.00&shippingFee=0.00&ctime=1&timestamp=2")
                .getBytes(StandardCharsets.UTF_8));

        assertThatThrownBy(() -> MeituanNotifyType.ORDER_STATUS.requireFields(badStatus))
                .isInstanceOf(MeituanProtocolException.class)
                .hasMessage("MEITUAN_FIELD_TYPE_MISMATCH:status");
    }

    @Test
    @DisplayName("SYNTHETIC_TEST: 接单必接 172 的字段形态被识别为「变体未支持」")
    void acceptedOrderVariantIsExplicitlyUnsupported() {
        // 172 使用蛇形字段；打到非接单地址时必须明确失败，不得静默成功。
        var acceptedVariant = MeituanFormDecoder.decode((
                "order_id=1&app_id=10001&app_poi_code=2&status=2&pay_type=2&total=1.00"
                        + "&original_price=1.00&shipping_fee=0.00&ctime=1&timestamp=2")
                .getBytes(StandardCharsets.UTF_8));

        assertThatThrownBy(() -> MeituanNotifyType.ORDER_STATUS.requireFields(acceptedVariant))
                .isInstanceOf(MeituanProtocolException.class)
                .hasMessage("MEITUAN_CALLBACK_VARIANT_UNSUPPORTED");
    }

    // ---------------------------------------------------------------- 业务键与事件 ID

    @Test
    @DisplayName("业务自然键：订单族取 order_id")
    void businessKeyFollowsBusinessFamily() throws IOException {
        assertThat(MeituanEventMapper.businessKey(MeituanNotifyType.ORDER_STATUS,
                form("order/non-accepting-order-status-2.form"))).isEqualTo("9000000000000000001");
        assertThat(MeituanEventMapper.businessKey(MeituanNotifyType.PARTIAL_REFUND,
                form("refund/partial-refund-notify-part.form"))).isEqualTo("80000000001");
    }

    @Test
    @DisplayName("sourceInstanceId 使用 app_id + app_poi_code 组合，区分同 AppID 下不同门店")
    void sourceInstanceIdCombinesAppAndPoi() throws IOException {
        assertThat(MeituanEventMapper.sourceInstanceId(form("order/non-accepting-order-status-2.form")))
                .isEqualTo("10001-2000001");
        assertThat(MeituanEventMapper.sourceInstanceId(form("order/non-accepting-order-status-4.form")))
                .isEqualTo("10001-2000002");
    }

    @Test
    @DisplayName("sourceEventId 由「业务键 + 通知类型 + 时间」组成，同一报文稳定")
    void sourceEventIdIsStableForSameCallback() throws IOException {
        var first = form("order/non-accepting-order-status-2.form");
        var second = form("order/non-accepting-order-status-2.form");

        String id1 = MeituanEventMapper.sourceEventId(MeituanNotifyType.ORDER_STATUS, first);
        String id2 = MeituanEventMapper.sourceEventId(MeituanNotifyType.ORDER_STATUS, second);
        assertThat(id1).isEqualTo(id2).isEqualTo("9000000000000000001:441:1796539415");
    }

    @Test
    @DisplayName("配送 sourceEventId 使用独立 440 官方编号，不与 441 冲突")
    void deliverySourceEventIdUsesOfficialCode() throws IOException {
        String id = MeituanEventMapper.sourceEventId(
                MeituanNotifyType.DELIVERY_STATUS, form("order/non-accepting-delivery-status.form"));
        assertThat(id).isEqualTo("9000000000000000006:440:1796539410");
        assertThat(id).doesNotContain(":441:");
    }

    @Test
    @DisplayName("退款 sourceEventId 带上来源 notify_type，part 与 agree 互不覆盖")
    void refundSourceEventIdKeepsOriginalNotifyType() throws IOException {
        String part = MeituanEventMapper.sourceEventId(
                MeituanNotifyType.PARTIAL_REFUND, form("refund/partial-refund-notify-part.form"));
        String agree = MeituanEventMapper.sourceEventId(
                MeituanNotifyType.PARTIAL_REFUND, form("refund/partial-refund-notify-agree.form"));

        assertThat(part).isEqualTo("80000000001:part:1796538931");
        assertThat(agree).isEqualTo("80000000001:agree:1796538930");
        assertThat(part).isNotEqualTo(agree);
    }

    @Test
    @DisplayName("来源时间从 Unix 秒解析")
    void occurredAtParsesEpochSecond() throws IOException {
        assertThat(MeituanEventMapper.occurredAt(MeituanNotifyType.ORDER_STATUS,
                form("order/non-accepting-order-status-2.form")))
                .isEqualTo(Instant.ofEpochSecond(1796539415));
    }

    @Test
    @DisplayName("SYNTHETIC_TEST: 非法时间明确失败，不猜默认值")
    void invalidTimestampIsRejected() {
        var bad = MeituanFormDecoder.decode(
                "order_id=1&timestamp=not-a-number".getBytes(StandardCharsets.UTF_8));
        assertThatThrownBy(() -> MeituanEventMapper.occurredAt(MeituanNotifyType.ORDER_STATUS, bad))
                .isInstanceOf(MeituanProtocolException.class)
                .hasMessage("MEITUAN_FIELD_TYPE_MISMATCH:timestamp");
    }

    // ---------------------------------------------------------------- 映射

    @Test
    @DisplayName("VERIFIED_SAMPLE: 映射结果保留原始字段名与原始值，sig 不进入结果")
    void mappingPreservesRawFieldsAndDropsSignature() throws IOException {
        var form = form("order/non-accepting-order-status-2.form");
        ObjectNode mapped = MAPPER.map(MeituanNotifyType.ORDER_STATUS, form,
                "9000000000000000001:441:1796539415", Instant.ofEpochSecond(1796539415),
                MeituanSignatureVerifier.Outcome.VERIFIED);

        assertThat(mapped.path("notifyType").asText()).isEqualTo("441");
        assertThat(mapped.path("mappingVersion").asInt()).isEqualTo(1);
        assertThat(mapped.path("signatureStatus").asText()).isEqualTo("VERIFIED");

        var fields = mapped.path("fields");
        assertThat(fields.path("wm_poi_name").asText()).isEqualTo("示例门店");
        assertThat(fields.path("total").asText()).isEqualTo("17.25");
        assertThat(fields.path("status").asText()).isEqualTo("2");
        // 原始字段全部保留（60 字段减去 sig）。
        assertThat(fields.size()).isEqualTo(59);
        // sig 不进入映射结果。
        assertThat(fields.has("sig")).isFalse();
        assertThat(mapped.toString()).doesNotContain("REDACTED");
    }

    @Test
    @DisplayName("VERIFIED_SAMPLE: reconciliationExtras 在 poiReceiveDetail 内层被再次解析")
    void reconciliationExtrasIsParsedAsNestedJson() throws IOException {
        var form = form("order/non-accepting-order-status-2.form");
        ObjectNode mapped = MAPPER.map(MeituanNotifyType.ORDER_STATUS, form,
                "event-1", Instant.ofEpochSecond(1796539415), MeituanSignatureVerifier.Outcome.VERIFIED);

        var detail = mapped.path("structured").path("poiReceiveDetail");
        assertThat(detail.isObject()).isTrue();
        assertThat(detail.path("onlinePayment").asLong()).isEqualTo(1725L);
        assertThat(detail.path("wmPoiReceiveCent").asLong()).isEqualTo(1299L);
        assertThat(detail.path("logisticsFee").asLong()).isEqualTo(370L);
        assertThat(detail.path("foodShareFeeChargeByPoi").asLong()).isEqualTo(456L);

        // 内层 JSON 被解析为对象，而不是保留为字符串。
        var extras = detail.path("reconciliationExtras");
        assertThat(extras.isObject()).isTrue();
        assertThat(extras.path("technicalServiceFee").asDouble()).isEqualTo(0.96);
        assertThat(extras.path("chargeMode").asInt()).isEqualTo(4);
        assertThat(extras.size()).isEqualTo(9);
        // 无映射错误。
        assertThat(mapped.has("mappingErrors")).isFalse();
    }

    @Test
    @DisplayName("VERIFIED_SAMPLE: 嵌套数组字段被解析为 JSON 数组")
    void nestedArrayFieldsBecomeJsonArrays() throws IOException {
        var form = form("order/non-accepting-order-status-2.form");
        ObjectNode mapped = MAPPER.map(MeituanNotifyType.ORDER_STATUS, form,
                "event-1", Instant.ofEpochSecond(1796539415), MeituanSignatureVerifier.Outcome.VERIFIED);

        var structured = mapped.path("structured");
        assertThat(structured.path("wmAppOrderFoods").isArray()).isTrue();
        assertThat(structured.path("wmAppOrderFoods").size()).isEqualTo(4);
        assertThat(structured.path("activity").isArray()).isTrue();
        assertThat(structured.path("activity").size()).isEqualTo(2);
        // 中文与 emoji 未被破坏。
        assertThat(structured.path("wmAppOrderFoods").get(0).path("food_name").asText())
                .contains("招牌茄子包");
    }

    @Test
    @DisplayName("SYNTHETIC_TEST: 白名单字段为空串时登记 EMPTY_VALUE，不解析成 JSON")
    void blankWhitelistedFieldRecordsEmptyValue() {
        var form = MeituanFormDecoder.decode(
                "order_id=1&activity=".getBytes(StandardCharsets.UTF_8));
        ObjectNode mapped = MAPPER.map(MeituanNotifyType.ORDER_STATUS, form,
                "event-1", Instant.ofEpochSecond(1), MeituanSignatureVerifier.Outcome.VERIFIED);

        assertThat(mapped.path("mappingErrors").path("activity").asText()).isEqualTo("EMPTY_VALUE");
        assertThat(mapped.path("structured").has("activity")).isFalse();
    }

    @Test
    @DisplayName("SYNTHETIC_TEST: 白名单字段非法 JSON 时登记 INVALID_JSON，原文仍保留在 fields")
    void invalidJsonFieldRecordsErrorButKeepsRawValue() {
        var form = MeituanFormDecoder.decode(
                "order_id=1&activity=not-json".getBytes(StandardCharsets.UTF_8));
        ObjectNode mapped = MAPPER.map(MeituanNotifyType.ORDER_STATUS, form,
                "event-1", Instant.ofEpochSecond(1), MeituanSignatureVerifier.Outcome.VERIFIED);

        assertThat(mapped.path("mappingErrors").path("activity").asText()).isEqualTo("INVALID_JSON");
        assertThat(mapped.path("structured").has("activity")).isFalse();
        // 原始值不丢失。
        assertThat(mapped.path("fields").path("activity").asText()).isEqualTo("not-json");
    }

    @Test
    @DisplayName("SYNTHETIC_TEST: reconciliationExtras 为空串时登记 EMPTY_VALUE")
    void blankReconciliationExtrasRecordsEmptyValue() {
        // poiReceiveDetail 解两次后是合法 JSON，但内层 reconciliationExtras 是空串。
        String detail = "%7B%22reconciliationExtras%22%3A%22%22%7D";
        var form = MeituanFormDecoder.decode(
                ("order_id=1&poiReceiveDetail=" + detail).getBytes(StandardCharsets.UTF_8));
        ObjectNode mapped = MAPPER.map(MeituanNotifyType.ORDER_STATUS, form,
                "event-1", Instant.ofEpochSecond(1), MeituanSignatureVerifier.Outcome.VERIFIED);

        assertThat(mapped.path("mappingErrors").path("reconciliationExtras").asText())
                .isEqualTo("EMPTY_VALUE");
        // 内层字段仍是空串，未被替换成对象或 0。
        assertThat(mapped.path("structured").path("poiReceiveDetail")
                .path("reconciliationExtras").asText()).isEmpty();
    }

    @Test
    @DisplayName("VERIFIED_SAMPLE: 映射输出字节稳定（同一输入产生相同 JSON）")
    void mappingOutputIsByteStable() throws IOException {
        var form = form("order/non-accepting-order-status-2.form");
        byte[] first = MAPPER.map(MeituanNotifyType.ORDER_STATUS, form,
                "event-1", Instant.ofEpochSecond(1796539415), MeituanSignatureVerifier.Outcome.VERIFIED)
                .toString().getBytes(StandardCharsets.UTF_8);
        byte[] second = MAPPER.map(MeituanNotifyType.ORDER_STATUS, form,
                "event-1", Instant.ofEpochSecond(1796539415), MeituanSignatureVerifier.Outcome.VERIFIED)
                .toString().getBytes(StandardCharsets.UTF_8);

        // 字节稳定是幂等键（payload_sha256）可复现的前提。
        assertThat(first).isEqualTo(second);
    }

    @Test
    @DisplayName("VERIFIED_SAMPLE: 订单报文映射不含支付交易号，映射层不凭空生成支付流水标识")
    void orderMappingHasNoPaymentTransactionId() throws IOException {
        var form = form("order/non-accepting-order-status-2.form");
        ObjectNode mapped = MAPPER.map(MeituanNotifyType.ORDER_STATUS, form,
                "event-1", Instant.ofEpochSecond(1796539415), MeituanSignatureVerifier.Outcome.VERIFIED);

        var fields = mapped.path("fields");
        // 业务事实：样本中没有支付交易号，映射也不得凭空生成。
        assertThat(fields.has("payment_transaction_id")).isFalse();
        assertThat(fields.has("transaction_id")).isFalse();
    }

    @Test
    @DisplayName("VERIFIED_SAMPLE: 退款映射根层是 refund_id，agree 原文保留，不生成支付交易号或到账状态")
    void refundMappingKeepsOriginalNotifyTypeAndDoesNotInventPaymentFacts() throws IOException {
        ObjectNode part = MAPPER.map(MeituanNotifyType.PARTIAL_REFUND,
                form("refund/partial-refund-notify-part.form"),
                "80000000001:part:1796538931", Instant.ofEpochSecond(1796538931),
                MeituanSignatureVerifier.Outcome.VERIFIED);
        ObjectNode agree = MAPPER.map(MeituanNotifyType.PARTIAL_REFUND,
                form("refund/partial-refund-notify-agree.form"),
                "80000000001:agree:1796538930", Instant.ofEpochSecond(1796538930),
                MeituanSignatureVerifier.Outcome.VERIFIED);

        assertThat(part.path("notifyType").asText()).isEqualTo("refund");
        assertThat(part.path("callbackPath").asText()).isEqualTo("refund");
        assertThat(part.path("refund_id").asText()).isEqualTo("80000000001");
        assertThat(part.has("order_id")).isFalse();
        assertThat(part.path("fields").path("order_id").asText()).isEqualTo("9000000000000000012");
        assertThat(part.path("fields").path("notify_type").asText()).isEqualTo("part");
        assertThat(part.path("fields").path("money").asText()).isEqualTo("7.17");
        assertThat(part.path("structured").path("food").isArray()).isTrue();

        assertThat(agree.path("fields").path("notify_type").asText()).isEqualTo("agree");
        assertThat(agree.path("fields").path("notify_type").asText()).isNotEqualTo("arrived");
        assertThat(agree.path("fields").has("refund_status")).isFalse();
        assertThat(agree.path("fields").has("payment_transaction_id")).isFalse();
        assertThat(agree.path("fields").has("original_payment_transaction_id")).isFalse();
        assertThat(agree.toString()).doesNotContain("ARRIVED");
    }
}
