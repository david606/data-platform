package com.mtx.dataplatform.ingestion.source.taobao;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 验证淘宝 217 JSON 解析、{@code message} 二次解析与必填字段。
 *
 * <p>证据等级：{@code SYNTHETIC_TEST}。仓库内没有脱敏真实 217 JSON。</p>
 */
class TaobaoCallbackParserTest {

    private final TaobaoCallbackParser parser = new TaobaoCallbackParser(new ObjectMapper());

    static String unsigned217() {
        return "{\"type\":217,\"message\":\"{\\\"id\\\":\\\"8097180360010136914\\\",\\\"shopId\\\":\\\"S2\\\"}\","
                + "\"appId\":\"10001\",\"timestamp\":1000,\"requestId\":\"third-217\"}";
    }

    static String unsigned217WithoutShop() {
        return "{\"type\":217,\"message\":\"{\\\"id\\\":\\\"8097180360010136914\\\"}\","
                + "\"appId\":\"10001\",\"timestamp\":1000,\"requestId\":\"third-217\"}";
    }

    static String unsignedRefund(int type) {
        return "{\"type\":" + type
                + ",\"message\":\"{\\\"orderId\\\":\\\"8097180360010136914\\\"}\","
                + "\"appId\":\"10001\",\"timestamp\":2000,\"requestId\":\"third-" + type + "\"}";
    }

    @Test
    @DisplayName("SYNTHETIC_TEST: 217 订单号取 message.id，并完成 message 二次解析")
    void parses217AndReparsesMessageObject() {
        var parsed = parser.parse(unsigned217().getBytes(StandardCharsets.UTF_8));

        assertThat(parsed.type()).isEqualTo(217);
        assertThat(parsed.orderId()).isEqualTo("8097180360010136914");
        assertThat(parsed.appId()).isEqualTo("10001");
        assertThat(parsed.shopId()).isEqualTo("S2");
        assertThat(parsed.requestId()).isEqualTo("third-217");
        assertThat(parsed.timestamp()).isEqualTo("1000");
        assertThat(parsed.occurredAt()).isEqualTo(Instant.parse("1970-01-01T00:16:40Z"));
        assertThat(parsed.message().path("id").asText()).isEqualTo("8097180360010136914");
        assertThat(parsed.sourceEventId()).isEqualTo("8097180360010136914:217:1000");
        assertThat(parsed.sourceInstanceId()).isEqualTo("10001");
    }

    @Test
    @DisplayName("SYNTHETIC_TEST: 缺少 shopId 仍可解析，不补默认门店")
    void missingShopIdIsAllowed() {
        var parsed = parser.parse(unsigned217WithoutShop().getBytes(StandardCharsets.UTF_8));
        assertThat(parsed.shopId()).isNull();
        assertThat(parsed.orderId()).isEqualTo("8097180360010136914");
    }

    @Test
    @DisplayName("SYNTHETIC_TEST: 217 不得改用 message.orderId")
    void rejects217WhenOnlyOrderIdIsPresent() {
        String body = "{\"type\":217,\"message\":\"{\\\"orderId\\\":\\\"8097180360010136914\\\"}\","
                + "\"appId\":\"10001\",\"timestamp\":1000,\"requestId\":\"third-217\"}";
        assertThatThrownBy(() -> parser.parse(body.getBytes(StandardCharsets.UTF_8)))
                .isInstanceOf(TaobaoProtocolException.class)
                .hasMessage("TAOBAO_ORDER_ID_MISSING");
    }

    @Test
    @DisplayName("SYNTHETIC_TEST: message 必须是 JSON 字符串，对象形态拒绝")
    void rejectsMessageThatIsAlreadyAnObject() {
        String body = "{\"type\":217,\"message\":{\"id\":\"8097180360010136914\"},"
                + "\"appId\":\"10001\",\"timestamp\":1000,\"requestId\":\"third-217\"}";
        assertThatThrownBy(() -> parser.parse(body.getBytes(StandardCharsets.UTF_8)))
                .isInstanceOf(TaobaoProtocolException.class)
                .hasMessage("TAOBAO_FIELD_MISSING:message");
    }

    @Test
    @DisplayName("SYNTHETIC_TEST: 退款 23/25/33/35/37/39 订单号取 message.orderId")
    void parsesRefundNotifyFromMessageOrderId() {
        for (int type : new int[] {23, 25, 33, 35, 37, 39}) {
            var parsed = parser.parse(unsignedRefund(type).getBytes(StandardCharsets.UTF_8));
            assertThat(parsed.type()).isEqualTo(type);
            assertThat(parsed.orderId()).isEqualTo("8097180360010136914");
            assertThat(parsed.sourceEventId()).isEqualTo("8097180360010136914:" + type + ":2000");
            assertThat(parsed.refundNotify()).isTrue();
        }
    }

    @Test
    @DisplayName("SYNTHETIC_TEST: 退款通知不得改用 message.id")
    void rejectsRefundWhenOnlyIdIsPresent() {
        String body = "{\"type\":33,\"message\":\"{\\\"id\\\":\\\"8097180360010136914\\\"}\","
                + "\"appId\":\"10001\",\"timestamp\":2000,\"requestId\":\"third-33\"}";
        assertThatThrownBy(() -> parser.parse(body.getBytes(StandardCharsets.UTF_8)))
                .isInstanceOf(TaobaoProtocolException.class)
                .hasMessage("TAOBAO_ORDER_ID_MISSING");
    }

    @Test
    @DisplayName("SYNTHETIC_TEST: 非 217 且非 23/25/33/35/37/39 类型在本入口明确拒绝")
    void rejectsNon217Type() {
        String body = "{\"type\":12,\"message\":\"{\\\"orderId\\\":\\\"1\\\"}\","
                + "\"appId\":\"10001\",\"timestamp\":1000,\"requestId\":\"third-12\"}";
        assertThatThrownBy(() -> parser.parse(body.getBytes(StandardCharsets.UTF_8)))
                .isInstanceOf(TaobaoProtocolException.class)
                .hasMessage("TAOBAO_CALLBACK_TYPE_UNSUPPORTED:12");
    }

    @Test
    @DisplayName("SYNTHETIC_TEST: 缺少 requestId 拒绝")
    void rejectsMissingRequestId() {
        String body = "{\"type\":217,\"message\":\"{\\\"id\\\":\\\"8097180360010136914\\\"}\","
                + "\"appId\":\"10001\",\"timestamp\":1000}";
        assertThatThrownBy(() -> parser.parse(body.getBytes(StandardCharsets.UTF_8)))
                .isInstanceOf(TaobaoProtocolException.class)
                .hasMessage("TAOBAO_FIELD_MISSING:requestId");
    }

    @Test
    @DisplayName("SYNTHETIC_TEST: 毫秒时间戳按旧 codec 分界规范化")
    void millisecondTimestampIsNormalized() {
        String body = "{\"type\":217,\"message\":\"{\\\"id\\\":\\\"8097180360010136914\\\"}\","
                + "\"appId\":\"10001\",\"timestamp\":10000000000,\"requestId\":\"third-217\"}";
        var parsed = parser.parse(body.getBytes(StandardCharsets.UTF_8));
        assertThat(parsed.occurredAt()).isEqualTo(Instant.parse("1970-04-26T17:46:40Z"));
    }
}
