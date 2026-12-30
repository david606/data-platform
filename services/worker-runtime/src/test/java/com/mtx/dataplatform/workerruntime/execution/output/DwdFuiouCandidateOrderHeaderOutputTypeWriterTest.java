package com.mtx.dataplatform.workerruntime.execution.output;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.example.DwdFuiouCandidateOrderHeaderRow;
import com.mtx.dataplatform.workerruntime.execution.ClaimOutputTypeWriter;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

class DwdFuiouCandidateOrderHeaderOutputTypeWriterTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final ClaimOutputTypeWriter.ClaimIdentity IDENTITY =
            new ClaimOutputTypeWriter.ClaimIdentity("task-1", "attempt-1", 7L, 3L);
    private static final String DIGEST = "a".repeat(64);

    private final DwdFuiouCandidateOrderHeaderOutputTypeWriter writer =
            new DwdFuiouCandidateOrderHeaderOutputTypeWriter(
                    mock(DorisDwdFuiouCandidateOrderHeaderWriter.class), MAPPER);

    @Test
    void shouldParseCandidateHeaderAndKeepUnconfirmedMarkers() {
        String content = """
                {"output_type":"DWD_FUIOU_CANDIDATE_ORDER_HEADER_V1","rows":[{
                  "order_no":"1000000001","shop_id":"0","mchnt_cd":"REDACTED",
                  "source_order_type":"01","channel_type":"00","push_type":"1",
                  "raw_order_state":"03","order_amt":"2750","pay_amt":"2750",
                  "amount_unit":"UNCONFIRMED","crt_tm":"1798443729000","time_epoch":"UNCONFIRMED",
                  "dine_in_rule":"FUIOU_DINE_IN_CANDIDATE_ORDER_TYPE_01",
                  "ods_dataset_version_id":"version-1","ods_content_digest":"%s"}]}
                """.formatted(DIGEST);
        DwdFuiouCandidateOrderHeaderRow row =
                (DwdFuiouCandidateOrderHeaderRow) writer.parse(content, IDENTITY);
        assertThat(row.orderNo()).isEqualTo("1000000001");
        assertThat(row.amountUnit()).isEqualTo("UNCONFIRMED");
        assertThat(row.timeEpoch()).isEqualTo("UNCONFIRMED");
        assertThat(row.dineInRule()).isEqualTo(DwdFuiouCandidateOrderHeaderRow.DINE_IN_RULE);
        assertThat(writer.physicalLocator(IDENTITY))
                .isEqualTo("doris://data_platform_poc/dwd_fuiou_candidate_order_header/task-1/attempt-1/7/3");
    }

    @Test
    void shouldRejectConfirmedDineInRule() {
        String content = """
                {"output_type":"DWD_FUIOU_CANDIDATE_ORDER_HEADER_V1","rows":[{
                  "order_no":"1000000001","shop_id":"0","mchnt_cd":"REDACTED",
                  "source_order_type":"01","channel_type":"00","push_type":"1",
                  "raw_order_state":"03","order_amt":"2750","pay_amt":"2750",
                  "amount_unit":"UNCONFIRMED","crt_tm":"1798443729000","time_epoch":"UNCONFIRMED",
                  "dine_in_rule":"CONFIRMED_DINE_IN",
                  "ods_dataset_version_id":"version-1","ods_content_digest":"%s"}]}
                """.formatted(DIGEST);
        assertThatThrownBy(() -> writer.parse(content, IDENTITY))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("DWD_FUIOU_CANDIDATE_ORDER_HEADER_DINE_IN_RULE_INVALID");
    }
}
