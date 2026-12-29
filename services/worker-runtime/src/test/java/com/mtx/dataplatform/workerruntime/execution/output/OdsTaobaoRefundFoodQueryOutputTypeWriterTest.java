package com.mtx.dataplatform.workerruntime.execution.output;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.example.OdsTaobaoRefundFoodQueryRow;
import com.mtx.dataplatform.workerruntime.execution.ClaimOutputTypeWriter;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class OdsTaobaoRefundFoodQueryOutputTypeWriterTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final ClaimOutputTypeWriter.ClaimIdentity IDENTITY =
            new ClaimOutputTypeWriter.ClaimIdentity("task-1", "attempt-1", 7L, 3L);
    private static final String DIGEST = "a".repeat(64);

    private final OdsTaobaoRefundFoodQueryOutputTypeWriter writer =
            new OdsTaobaoRefundFoodQueryOutputTypeWriter(mock(DorisTaobaoRefundFoodQueryWriter.class), MAPPER);

    @Test
    void shouldParseRefundFoodQueryObservationRow() {
        String content = """
                {"output_type":"ODS_TAOBAO_REFUND_FOOD_QUERY_V1","rows":[{
                  "order_id":"8097180360010136914",
                  "trigger_notify_type":"33",
                  "trigger_source_event_id":"8097180360010136914:33:2000",
                  "order_anchor_source_event_id":"8097180360010136914:217:1000",
                  "trigger_request_id":"third-33","source_app_id":"10001",
                  "query_action":"queryRefundFoodInfos","query_result_seq":"1",
                  "queried_at":"2026-12-29T08:00:00Z",
                  "query_http_status":"200","goods_list_json":"[]",
                  "query_response_json":"{\\"goodsList\\":[]}",
                  "result_summary":"httpStatus=200;goodsListPresent=true;goodsListSize=0",
                  "query_response_sha256":"%s",
                  "input_ref":"ingestion-record/1/raw-payload","input_version":"v1",
                  "input_content_type":"application/json","raw_payload_sha256":"%s"}]}
                """.formatted(DIGEST, DIGEST);
        OdsTaobaoRefundFoodQueryRow row = (OdsTaobaoRefundFoodQueryRow) writer.parse(content, IDENTITY);
        assertThat(row.orderId()).isEqualTo("8097180360010136914");
        assertThat(row.queryAction()).isEqualTo("queryRefundFoodInfos");
        assertThat(row.queryResultSeq()).isEqualTo(1L);
        assertThat(writer.schema().storageProfileId())
                .isEqualTo("doris-example-taobao-refund-food-query-v1");
        assertThat(writer.physicalLocator(IDENTITY))
                .isEqualTo("doris://data_platform_poc/ods_taobao_refund_food_query/task-1/attempt-1/7/3");
    }
}
