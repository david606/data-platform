package com.mtx.dataplatform.ingestion.source.jd;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class JdNewOrderParserTest {

    private final JdNewOrderParser parser = new JdNewOrderParser(new ObjectMapper());

    @Test
    void shouldParseSyntheticNewOrderFieldsAsRawText() {
        var parsed = parser.parse("newOrder", JdNewOrderSamples.APP_KEY, "A".repeat(32),
                JdNewOrderSamples.PARAM_JSON, false);
        assertThat(parsed.billId()).isEqualTo(JdNewOrderSamples.BILL_ID);
        assertThat(parsed.status()).isEqualTo("32000");
        assertThat(parsed.timestamp()).isEqualTo(JdNewOrderSamples.TIMESTAMP);
        assertThat(parsed.occurredAt()).isEqualTo(java.time.Instant.parse("2026-09-01T10:29:58Z"));
        assertThat(parsed.messageType()).isEqualTo("newOrder");
        assertThat(parsed.encrypted()).isFalse();
    }

    @Test
    void shouldRejectMissingBillId() {
        assertThatThrownBy(() -> parser.parse("newOrder", JdNewOrderSamples.APP_KEY, "A".repeat(32),
                "{\"statusId\":\"32000\",\"timestamp\":\"2026-09-01 18:29:58\"}", false))
                .isInstanceOf(JdProtocolException.class)
                .extracting(exception -> ((JdProtocolException) exception).code())
                .isEqualTo("JD_BILL_ID_MISSING");
    }

    @Test
    void shouldRejectLegacyStatusFieldWithoutStatusId() {
        assertThatThrownBy(() -> parser.parse("newOrder", JdNewOrderSamples.APP_KEY, "A".repeat(32),
                "{\"billId\":\"JD20261229001\",\"status\":\"32000\",\"timestamp\":\"2026-09-01 18:29:58\"}",
                false))
                .isInstanceOf(JdProtocolException.class)
                .extracting(exception -> ((JdProtocolException) exception).code())
                .isEqualTo("JD_STATUS_ID_MISSING");
    }

    @Test
    void shouldRejectUnsupportedMessageType() {
        assertThatThrownBy(() -> parser.parse("pushDeliveryStatus", JdNewOrderSamples.APP_KEY, "A".repeat(32),
                JdNewOrderSamples.PARAM_JSON, false))
                .isInstanceOf(JdProtocolException.class)
                .extracting(exception -> ((JdProtocolException) exception).code())
                .isEqualTo("JD_MESSAGE_TYPE_UNSUPPORTED:pushDeliveryStatus");
    }
}
