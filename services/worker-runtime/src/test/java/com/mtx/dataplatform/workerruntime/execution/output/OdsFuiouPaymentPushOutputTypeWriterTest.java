package com.mtx.dataplatform.workerruntime.execution.output;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.example.OdsFuiouPaymentPushRow;
import com.mtx.dataplatform.workerruntime.execution.ClaimOutputTypeWriter;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

class OdsFuiouPaymentPushOutputTypeWriterTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final ClaimOutputTypeWriter.ClaimIdentity IDENTITY =
            new ClaimOutputTypeWriter.ClaimIdentity("task-1", "attempt-1", 7L, 3L);
    private static final String DIGEST = "a".repeat(64);

    private final OdsFuiouPaymentPushOutputTypeWriter writer =
            new OdsFuiouPaymentPushOutputTypeWriter(mock(DorisFuiouPaymentPushWriter.class), MAPPER);

    private static String content() {
        return """
                {"output_type":"ODS_FUIOU_PAYMENT_PUSH_V1","rows":[{
                  "pay_ssn":"REDACTED_PAY_SSN","pay_tm":"2026-01-01 12:00:00","mchnt_cd":"REDACTED_MCHNT",
                  "pay_state":"1","source_pay_ssn":"","refund_tm":null,"refund_amt":null,
                  "fy_settle":"true","acnt_no_info_list":"[]","pay_amt":"1500","order_no":"0",
                  "raw_json":"{\\"paySsn\\":\\"REDACTED_PAY_SSN\\"}",
                  "input_ref":"ingestion-record/1/raw-payload","input_version":"v1",
                  "input_content_type":"application/json","raw_payload_sha256":"%s"}]}
                """.formatted(DIGEST);
    }

    @Test
    void shouldParseIndependentSchemaAndEmptySourcePaySsn() {
        OdsFuiouPaymentPushRow row = (OdsFuiouPaymentPushRow) writer.parse(content(), IDENTITY);
        assertThat(row.paySsn()).isEqualTo("REDACTED_PAY_SSN");
        assertThat(row.sourcePaySsn()).isNull();
        assertThat(row.refundTm()).isNull();
        assertThat(writer.schema()).isEqualTo(OdsFuiouPaymentPushRow.SCHEMA);
        assertThat(writer.physicalLocator(IDENTITY))
                .isEqualTo("doris://data_platform_poc/ods_fuiou_payment_push/task-1/attempt-1/7/3");
    }

    @Test
    void shouldRejectAnotherOutputType() {
        String otherType = content().replace("ODS_FUIOU_PAYMENT_PUSH_V1", "ODS_FUIOU_ORDER_PUSH_V1");
        assertThatThrownBy(() -> writer.parse(otherType, IDENTITY))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("ODS_FUIOU_PAYMENT_PUSH_OUTPUT_TYPE_MISMATCH");
    }
}
