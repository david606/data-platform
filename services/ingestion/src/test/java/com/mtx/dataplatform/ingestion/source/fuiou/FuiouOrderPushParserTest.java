package com.mtx.dataplatform.ingestion.source.fuiou;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class FuiouOrderPushParserTest {

    private final FuiouOrderPushParser parser = new FuiouOrderPushParser(new ObjectMapper());

    @Test
    void shouldParsePe43OrderType01FieldsAsRawText() {
        var parsed = parser.parse(FuiouOrderPushSamples.signed("order-push-01.json"));
        assertThat(parsed.orderNo()).isEqualTo("1000000001");
        assertThat(parsed.orderType()).isEqualTo("01");
        assertThat(parsed.pushType()).isEqualTo("1");
        assertThat(parsed.recUpdTm()).isEqualTo("1798443730000");
        assertThat(parsed.mchntCd()).isEqualTo("REDACTED");
        assertThat(parsed.shopId()).isEqualTo("0");
        assertThat(parsed.orderState()).isEqualTo("03");
        assertThat(parsed.orderAmt()).isEqualTo("2750");
        assertThat(parsed.payAmt()).isEqualTo("2750");
        assertThat(parsed.crtTm()).isEqualTo("1798443729000");
        assertThat(parsed.channelType()).isEqualTo("00");
        assertThat(parsed.paySsn()).isEqualTo("REDACTED");
        assertThat(parsed.sourceEventId()).hasSize(32);
    }

    @Test
    void shouldRejectUnsupportedPushType() {
        assertThatThrownBy(() -> parser.parse(
                FuiouOrderPushSamples.signed("order-push-unsupported-push-type.json")))
                .isInstanceOf(FuiouProtocolException.class)
                .extracting(exception -> ((FuiouProtocolException) exception).code())
                .isEqualTo("FUIOU_PUSH_TYPE_UNSUPPORTED:2");
    }
}
