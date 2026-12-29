package com.mtx.dataplatform.ingestion.source.fuiou;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class FuiouPaymentPushParserTest {

    private final FuiouPaymentPushParser parser = new FuiouPaymentPushParser(new ObjectMapper());

    @Test
    void shouldParsePayState1Sample() {
        var parsed = parser.parse(FuiouPaymentPushSamples.signed("payment-push-paystate-1.json"));
        assertThat(parsed.paySsn()).isEqualTo(FuiouPaymentPushSamples.PAY_SSN_SUCCESS);
        assertThat(parsed.payState()).isEqualTo("1");
        assertThat(parsed.payTm()).isEqualTo("2026-01-01 12:00:00");
        assertThat(parsed.sourcePaySsn()).isEmpty();
        assertThat(parsed.fySettle()).isTrue();
        assertThat(parsed.refundTm()).isNull();
        assertThat(parsed.refundAmt()).isNull();
        assertThat(parsed.acntNoInfoList()).contains("custAcntTp");
        assertThat(parsed.sourceEventId()).isEqualTo(parsed.paySsn());
    }

    @Test
    void shouldParsePayState2RefundSample() {
        var parsed = parser.parse(FuiouPaymentPushSamples.signed("payment-push-paystate-2.json"));
        assertThat(parsed.paySsn()).isEqualTo(FuiouPaymentPushSamples.PAY_SSN_REFUND);
        assertThat(parsed.payState()).isEqualTo("2");
        assertThat(parsed.sourcePaySsn()).isEqualTo("REDACTED_SOURCE_PAY_SSN");
        assertThat(parsed.fySettle()).isFalse();
        assertThat(parsed.refundTm()).isEqualTo("2026-01-01 12:05:00");
        assertThat(parsed.refundAmt()).isEqualTo("1150");
    }

    @Test
    void shouldRejectInvalidPayTm() {
        String body = FuiouPaymentPushSamples.unsigned("payment-push-paystate-1.json")
                .replace("2026-01-01 12:00:00", "2026/01/01");
        assertThatThrownBy(() -> parser.parse(body.getBytes()))
                .isInstanceOf(FuiouProtocolException.class)
                .extracting(exception -> ((FuiouProtocolException) exception).code())
                .isEqualTo("FUIOU_PAY_TM_INVALID");
    }

    @Test
    void shouldRejectMissingPaySsn() {
        String body = FuiouPaymentPushSamples.unsigned("payment-push-paystate-1.json")
                .replace("\"paySsn\": \"REDACTED_PAY_SSN\"", "\"paySsn\": \"\"");
        assertThatThrownBy(() -> parser.parse(body.getBytes()))
                .isInstanceOf(FuiouProtocolException.class)
                .extracting(exception -> ((FuiouProtocolException) exception).code())
                .isEqualTo("FUIOU_PAY_SSN_MISSING");
    }

    @Test
    void shouldKeepEmptySourcePaySsn() {
        var parsed = parser.parse(FuiouPaymentPushSamples.signed("payment-push-paystate-1.json"));
        assertThat(parsed.sourcePaySsn()).isEqualTo("");
    }
}
