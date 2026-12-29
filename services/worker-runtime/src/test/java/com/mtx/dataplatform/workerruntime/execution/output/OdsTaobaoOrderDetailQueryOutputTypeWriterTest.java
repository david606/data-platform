package com.mtx.dataplatform.workerruntime.execution.output;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.example.OdsTaobaoOrderDetailQueryRow;
import com.mtx.dataplatform.workerruntime.execution.ClaimOutputTypeWriter;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class OdsTaobaoOrderDetailQueryOutputTypeWriterTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final ClaimOutputTypeWriter.ClaimIdentity IDENTITY =
            new ClaimOutputTypeWriter.ClaimIdentity("task-1", "attempt-1", 7L, 3L);
    private static final String DIGEST = "a".repeat(64);

    private final OdsTaobaoOrderDetailQueryOutputTypeWriter writer =
            new OdsTaobaoOrderDetailQueryOutputTypeWriter(mock(DorisTaobaoOrderDetailQueryWriter.class), MAPPER);

    @Test
    void shouldParseQueryObservationRow() {
        String content = """
                {"output_type":"ODS_TAOBAO_ORDER_DETAIL_QUERY_V1","rows":[{
                  "order_id":"8097180360010136914",
                  "trigger_source_event_id":"8097180360010136914:217:1000",
                  "trigger_request_id":"third-217","source_app_id":"10001",
                  "query_action":"getOrder","queried_at":"2026-12-29T06:00:00Z",
                  "query_http_status":"200","query_response_json":"{\\"id\\":\\"8097180360010136914\\"}",
                  "query_response_sha256":"%s",
                  "input_ref":"ingestion-record/1/raw-payload","input_version":"v1",
                  "input_content_type":"application/json","raw_payload_sha256":"%s"}]}
                """.formatted(DIGEST, DIGEST);
        OdsTaobaoOrderDetailQueryRow row = (OdsTaobaoOrderDetailQueryRow) writer.parse(content, IDENTITY);
        assertThat(row.orderId()).isEqualTo("8097180360010136914");
        assertThat(row.queryAction()).isEqualTo("getOrder");
        assertThat(writer.schema().storageProfileId())
                .isEqualTo("doris-example-taobao-order-detail-query-v1");
        assertThat(writer.physicalLocator(IDENTITY))
                .isEqualTo("doris://data_platform_poc/ods_taobao_order_detail_query/task-1/attempt-1/7/3");
    }
}
