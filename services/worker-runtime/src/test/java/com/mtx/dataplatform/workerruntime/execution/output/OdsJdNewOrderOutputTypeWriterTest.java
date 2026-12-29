package com.mtx.dataplatform.workerruntime.execution.output;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.example.OdsJdNewOrderRow;
import com.mtx.dataplatform.workerruntime.execution.ClaimOutputTypeWriter;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

class OdsJdNewOrderOutputTypeWriterTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final ClaimOutputTypeWriter.ClaimIdentity IDENTITY =
            new ClaimOutputTypeWriter.ClaimIdentity("task-1", "attempt-1", 7L, 3L);
    private static final String DIGEST = "a".repeat(64);

    private final OdsJdNewOrderOutputTypeWriter writer =
            new OdsJdNewOrderOutputTypeWriter(mock(DorisJdNewOrderWriter.class), MAPPER);

    private static String content() {
        return """
                {"output_type":"ODS_JD_NEW_ORDER_V1","rows":[{
                  "bill_id":"JD20261229001","source_status":"32000","source_timestamp":"2026-09-01 18:29:58",
                  "message_type":"newOrder","app_key":"jd-test-app-key","encrypted":"false",
                  "input_ref":"ingestion-record/1/raw-payload","input_version":"v1",
                  "input_content_type":"application/json","raw_payload_sha256":"%s"}]}
                """.formatted(DIGEST);
    }

    @Test
    void shouldParseIndependentSchema() {
        OdsJdNewOrderRow row = (OdsJdNewOrderRow) writer.parse(content(), IDENTITY);
        assertThat(row.billId()).isEqualTo("JD20261229001");
        assertThat(row.sourceStatus()).isEqualTo("32000");
        assertThat(writer.schema()).isEqualTo(OdsJdNewOrderRow.SCHEMA);
        assertThat(writer.physicalLocator(IDENTITY))
                .isEqualTo("doris://data_platform_poc/ods_jd_new_order/task-1/attempt-1/7/3");
    }

    @Test
    void shouldRejectAnotherOutputType() {
        String otherType = content().replace("ODS_JD_NEW_ORDER_V1", "ODS_FUIOU_ORDER_PUSH_V1");
        assertThatThrownBy(() -> writer.parse(otherType, IDENTITY))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("ODS_JD_NEW_ORDER_OUTPUT_TYPE_MISMATCH");
    }
}
