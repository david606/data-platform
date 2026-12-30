package com.mtx.dataplatform.workerruntime.execution.output;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.example.OdsFuiouOrderPushRow;
import com.mtx.dataplatform.workerruntime.execution.ClaimOutputTypeWriter;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

class OdsFuiouOrderPushOutputTypeWriterTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final ClaimOutputTypeWriter.ClaimIdentity IDENTITY =
            new ClaimOutputTypeWriter.ClaimIdentity("task-1", "attempt-1", 7L, 3L);
    private static final String DIGEST = "a".repeat(64);

    private final OdsFuiouOrderPushOutputTypeWriter writer =
            new OdsFuiouOrderPushOutputTypeWriter(mock(DorisFuiouOrderPushWriter.class), MAPPER);

    private static String content(String orderType) {
        return """
                {"output_type":"ODS_FUIOU_ORDER_PUSH_V1","rows":[{
                  "order_no":"1000000001","order_type":"%s","push_type":"1",
                  "rec_upd_tm":"1798443730000","mchnt_cd":"REDACTED",
                  "shop_id":"0","order_state":"03","order_amt":"2750","pay_amt":"2750",
                  "crt_tm":"1798443729000","channel_type":"00","pay_ssn":"REDACTED",
                  "input_ref":"ingestion-record/1/raw-payload","input_version":"v1",
                  "input_content_type":"application/json","raw_payload_sha256":"%s"}]}
                """.formatted(orderType, DIGEST);
    }

    @Test
    void shouldParseRawOrderTypeAndIndependentSchema() {
        OdsFuiouOrderPushRow row = (OdsFuiouOrderPushRow) writer.parse(content("02"), IDENTITY);
        assertThat(row.orderType()).isEqualTo("02");
        assertThat(row.orderNo()).isEqualTo("1000000001");
        assertThat(writer.schema()).isEqualTo(OdsFuiouOrderPushRow.SCHEMA);
        assertThat(writer.physicalLocator(IDENTITY))
                .isEqualTo("doris://data_platform_poc/ods_fuiou_order_push/task-1/attempt-1/7/3");
    }

    @Test
    void shouldRejectAnotherOutputType() {
        String otherType = content("01").replace("ODS_FUIOU_ORDER_PUSH_V1", "ODS_TAOBAO_SHANGOU_ORDER_V1");
        assertThatThrownBy(() -> writer.parse(otherType, IDENTITY))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("ODS_FUIOU_ORDER_PUSH_OUTPUT_TYPE_MISMATCH");
    }
}
