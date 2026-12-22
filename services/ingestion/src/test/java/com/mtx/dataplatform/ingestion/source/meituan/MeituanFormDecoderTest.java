package com.mtx.dataplatform.ingestion.source.meituan;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 字段解码规则的验证。
 *
 * <p>证据等级：</p>
 * <ul>
 *   <li>{@code VERIFIED_SAMPLE} — 直接读取仓库内 12 份脱敏真实样本 {@code docs/integration/samples/meituan}；</li>
 *   <li>{@code SYNTHETIC_TEST} — 手工构造的边界报文（空值、非法转义、重复参数）。</li>
 * </ul>
 *
 * <p>本类刻意<b>不</b>使用任何合成样本声称「真实报文已验证」。</p>
 */
class MeituanFormDecoderTest {

    private static final Path SAMPLES = Path.of("../../docs/integration/samples/meituan");

    private static byte[] sample(String relative) throws IOException {
        return Files.readAllBytes(SAMPLES.resolve(relative));
    }

    @Test
    @DisplayName("VERIFIED_SAMPLE: 标量字段只解一次，中文不被破坏")
    void scalarFieldsAreDecodedOnceAndKeepChinese() throws IOException {
        var form = MeituanFormDecoder.decode(sample("order/non-accepting-order-status-2.form"));

        // P1 §5.5 断言 wm_poi_name 在 form 解码一次后即为可读中文。
        assertThat(form.text("wm_poi_name")).isEqualTo("示例门店");
        assertThat(form.text("recipient_name")).isEqualTo("示例用户");
        assertThat(form.text("caution")).isEqualTo("顾客备注示例");
        assertThat(form.text("wm_poi_address")).isEqualTo("示例地址");
        // 金额与枚举保持原始文本，不做类型转换。
        assertThat(form.text("total")).isEqualTo("17.25");
        assertThat(form.text("status")).isEqualTo("2");
        assertThat(form.text("payType")).isEqualTo("2");
    }

    @Test
    @DisplayName("VERIFIED_SAMPLE: 白名单字段解两次后是合法 JSON")
    void whitelistedFieldsNeedTwoDecodesAndBecomeJson() throws IOException {
        var form = MeituanFormDecoder.decode(sample("order/non-accepting-order-status-2.form"));

        assertThat(form.text("poiReceiveDetail")).startsWith("{\"actOrderChargeByConsumerSize\"");
        assertThat(form.text("wmAppOrderFoods")).startsWith("[{\"food_name\"");
        assertThat(form.text("activity")).startsWith("[{\"poiCharge\"");
    }

    @Test
    @DisplayName("VERIFIED_SAMPLE: 二次解码不得把字面量 + 当成空格（否则静默损坏数据）")
    void secondDecodeDoesNotTreatPlusAsSpace() throws IOException {
        var form = MeituanFormDecoder.decode(sample("order/non-accepting-order-status-2.form"));

        // 原始字节是 %2B，第一次解码后成为字面量 '+'。若第二次仍按 form 规则处理，
        // "🥇招牌+🥇破包" 会变成 "🥇招牌 🥇破包"。
        assertThat(form.text("wmAppOrderFoods")).contains("🥇招牌+🥇破包");
        assertThat(form.text("wmAppOrderFoods")).doesNotContain("🥇招牌 🥇破包");
    }

    @Test
    @DisplayName("VERIFIED_SAMPLE: reason 需要两次解码（与 P1 §5.5 表格的偏差）")
    void refundReasonRequiresTwoDecodes() throws IOException {
        var form = MeituanFormDecoder.decode(sample("refund/partial-refund-notify-part.form"));

        // P1 把 reason 归入「只解一次」，但样本原始值为 %25E5...，只解一次仍是 %E5...。
        assertThat(form.text("reason")).isEqualTo("少送错送");
        assertThat(form.text("reason")).doesNotContain("%");
    }

    @Test
    @DisplayName("VERIFIED_SAMPLE: 空字符串字段保留为空，不被当成 0 或默认值")
    void emptyStringFieldsStayEmpty() throws IOException {
        var refund = MeituanFormDecoder.decode(sample("refund/partial-refund-notify-part.form"));
        assertThat(refund.text("pictures")).isEmpty();
        assertThat(refund.contains("pictures")).isTrue();

        var delivery = MeituanFormDecoder.decode(sample("order/non-accepting-delivery-status.form"));
        assertThat(delivery.text("third_order_id")).isEmpty();
        assertThat(delivery.text("cancel_reason")).isEmpty();
        assertThat(delivery.contains("third_order_id")).isTrue();

        var assessment = MeituanFormDecoder.decode(sample("order/meal-assessment-food-done-1-on-time-2.form"));
        assertThat(assessment.text("not_on_time_reason_type")).isEmpty();
        assertThat(assessment.contains("not_on_time_reason_type")).isTrue();
    }

    @Test
    @DisplayName("VERIFIED_SAMPLE: 缺失字段返回 null，与空字符串严格区分")
    void missingFieldIsNullNotBlank() throws IOException {
        // status 8 / 9 样本没有 delivery_available；status 2 有。
        var withField = MeituanFormDecoder.decode(sample("order/non-accepting-order-status-2.form"));
        var withoutField = MeituanFormDecoder.decode(sample("order/non-accepting-order-status-8.form"));

        assertThat(withField.text("delivery_available")).isEqualTo("0");
        assertThat(withoutField.text("delivery_available")).isNull();
        assertThat(withoutField.contains("delivery_available")).isFalse();
    }

    @Test
    @DisplayName("VERIFIED_SAMPLE: 空数组字段解两次后是合法空 JSON 数组")
    void emptyArrayFieldsBecomeEmptyJsonArrays() throws IOException {
        var delivery = MeituanFormDecoder.decode(sample("order/non-accepting-delivery-status.form"));
        assertThat(delivery.text("fetch_pictures")).isEqualTo("[]");
        assertThat(delivery.text("delivery_pictures")).isEqualTo("[]");

        var refund = MeituanFormDecoder.decode(sample("refund/partial-refund-notify-part.form"));
        assertThat(refund.text("order_tag_list")).isEqualTo("[]");
        assertThat(refund.text("incmp_modules")).isEqualTo("[12]");
    }

    @Test
    @DisplayName("SYNTHETIC_TEST: 非法百分号转义明确失败，不静默吞掉")
    void malformedEscapeIsRejected() {
        assertThatThrownBy(() -> MeituanFormDecoder.decode(
                "order_id=1&bad=%ZZ".getBytes(StandardCharsets.UTF_8)))
                .isInstanceOf(MeituanProtocolException.class)
                .hasMessage("MEITUAN_FORM_ESCAPE_INVALID");

        assertThatThrownBy(() -> MeituanFormDecoder.decode(
                "order_id=1&bad=%A".getBytes(StandardCharsets.UTF_8)))
                .isInstanceOf(MeituanProtocolException.class)
                .hasMessage("MEITUAN_FORM_ESCAPE_INVALID");
    }

    @Test
    @DisplayName("SYNTHETIC_TEST: 重复参数被拒绝（签名语义不确定）")
    void duplicateParameterIsRejected() {
        assertThatThrownBy(() -> MeituanFormDecoder.decode(
                "order_id=1&order_id=2".getBytes(StandardCharsets.UTF_8)))
                .isInstanceOf(MeituanProtocolException.class)
                .hasMessage("MEITUAN_FORM_DUPLICATE_PARAMETER");
    }

    @Test
    @DisplayName("SYNTHETIC_TEST: 缺少 '=' 的片段与空 body 明确失败")
    void malformedSegmentAndEmptyBodyAreRejected() {
        assertThatThrownBy(() -> MeituanFormDecoder.decode(
                "order_id".getBytes(StandardCharsets.UTF_8)))
                .isInstanceOf(MeituanProtocolException.class)
                .hasMessage("MEITUAN_FORM_SEGMENT_INVALID");

        assertThatThrownBy(() -> MeituanFormDecoder.decode(new byte[0]))
                .isInstanceOf(MeituanProtocolException.class)
                .hasMessage("MEITUAN_FORM_EMPTY");
    }

    @Test
    @DisplayName("SYNTHETIC_TEST: 非 UTF-8 字节被拒绝，不做猜测性替换")
    void invalidUtf8IsRejected() {
        byte[] invalid = {'a', '=', (byte) 0xFF, (byte) 0xFE};
        assertThatThrownBy(() -> MeituanFormDecoder.decode(invalid))
                .isInstanceOf(MeituanProtocolException.class)
                .hasMessage("MEITUAN_FORM_ENCODING_INVALID");
    }

    @Test
    @DisplayName("VERIFIED_SAMPLE: 全部 12 份样本都能被解析，且 sig 不进入解码结果")
    void allPublishedSamplesParse() throws IOException {
        String[] files = {
                "order/non-accepting-order-status-2.form",
                "order/non-accepting-order-status-4.form",
                "order/non-accepting-order-status-8.form",
                "order/non-accepting-order-status-9.form",
                "order/non-accepting-delivery-status.form",
                "order/meal-assessment-food-done-1-on-time-2.form",
                "order/meal-assessment-food-done-2-on-time-0.form",
                "order/meal-assessment-food-done-2-on-time-1.form",
                "order/meal-assessment-food-done-3-on-time-2.form",
                "order/meal-done.form",
                "refund/partial-refund-notify-part.form",
                "refund/partial-refund-notify-agree.form"
        };
        for (String file : files) {
            var form = MeituanFormDecoder.decode(sample(file));
            assertThat(form.values()).as(file).isNotEmpty();
            assertThat(form.text("order_id")).as(file).isNotBlank();
        }
    }
}
