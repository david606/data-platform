package com.mtx.dataplatform.workerruntime.execution.output;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.CanonicalRow;
import com.mtx.dataplatform.contracts.ClaimOutputContentParser;
import com.mtx.dataplatform.contracts.ClaimOutputSchema;
import com.mtx.dataplatform.contracts.example.OdsTaobaoRefundFoodQueryRow;
import com.mtx.dataplatform.workerruntime.execution.ClaimOutputTypeWriter;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * {@code ODS_TAOBAO_REFUND_FOOD_QUERY_V1} 输出类型的写入实现。
 */
@Component
@ConditionalOnProperty(prefix = "platform.doris", name = "enabled", havingValue = "true")
public final class OdsTaobaoRefundFoodQueryOutputTypeWriter implements ClaimOutputTypeWriter {

    private static final List<String> BUSINESS_COLUMNS = List.of(
            "order_id", "trigger_notify_type", "trigger_source_event_id", "order_anchor_source_event_id",
            "trigger_request_id", "source_app_id", "query_action", "query_result_seq",
            "queried_at", "query_http_status", "goods_list_json", "query_response_json",
            "result_summary", "query_response_sha256", "input_ref", "input_version",
            "input_content_type", "raw_payload_sha256");

    private final DorisTaobaoRefundFoodQueryWriter dorisWriter;
    private final ObjectMapper mapper;

    @Autowired
    public OdsTaobaoRefundFoodQueryOutputTypeWriter(DorisTaobaoRefundFoodQueryWriter dorisWriter) {
        this(dorisWriter, new ObjectMapper());
    }

    public OdsTaobaoRefundFoodQueryOutputTypeWriter(
            DorisTaobaoRefundFoodQueryWriter dorisWriter, ObjectMapper mapper) {
        this.dorisWriter = Objects.requireNonNull(dorisWriter, "dorisWriter");
        this.mapper = Objects.requireNonNull(mapper, "mapper");
    }

    @Override
    public ClaimOutputSchema schema() {
        return OdsTaobaoRefundFoodQueryRow.SCHEMA;
    }

    @Override
    public Set<String> nullableColumns() {
        return OdsTaobaoRefundFoodQueryRow.NULLABLE_COLUMNS;
    }

    @Override
    public CanonicalRow parse(String outputContent, ClaimIdentity claimIdentity) {
        Objects.requireNonNull(claimIdentity, "claimIdentity");
        Map<String, String> values = ClaimOutputContentParser.parseSingleRowWithNullables(
                mapper, outputContent, OdsTaobaoRefundFoodQueryRow.OUTPUT_TYPE,
                BUSINESS_COLUMNS, nullableColumns(), "ODS_TAOBAO_REFUND_FOOD_QUERY");
        return new OdsTaobaoRefundFoodQueryRow(
                claimIdentity.taskId(),
                claimIdentity.attemptId(),
                claimIdentity.fencingToken(),
                claimIdentity.claimGeneration(),
                values.get("order_id"),
                values.get("trigger_notify_type"),
                values.get("trigger_source_event_id"),
                values.get("order_anchor_source_event_id"),
                values.get("trigger_request_id"),
                values.get("source_app_id"),
                values.get("query_action"),
                Long.parseLong(values.get("query_result_seq")),
                values.get("queried_at"),
                values.get("query_http_status"),
                values.get("goods_list_json"),
                values.get("query_response_json"),
                values.get("result_summary"),
                values.get("query_response_sha256"),
                values.get("input_ref"),
                values.get("input_version"),
                values.get("input_content_type"),
                values.get("raw_payload_sha256"));
    }

    @Override
    public ReadResult read(ClaimIdentity claimIdentity) {
        DorisTaobaoRefundFoodQueryWriter.ReadResult existing = dorisWriter.read(
                claimIdentity.taskId(), claimIdentity.attemptId(),
                claimIdentity.fencingToken(), claimIdentity.claimGeneration());
        return existing.present() ? ReadResult.found(existing.row()) : ReadResult.notFound();
    }

    @Override
    public void insert(CanonicalRow row) {
        if (!(row instanceof OdsTaobaoRefundFoodQueryRow queryRow)) {
            throw new IllegalArgumentException("ODS_TAOBAO_REFUND_FOOD_QUERY_ROW_TYPE_MISMATCH");
        }
        dorisWriter.write(queryRow);
    }

    @Override
    public String physicalLocator(ClaimIdentity claimIdentity) {
        return "doris://data_platform_poc/" + schema().table() + "/"
                + claimIdentity.taskId() + "/" + claimIdentity.attemptId() + "/"
                + claimIdentity.fencingToken() + "/" + claimIdentity.claimGeneration();
    }
}
