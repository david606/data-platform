package com.mtx.dataplatform.workerruntime.execution.output;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.CanonicalRow;
import com.mtx.dataplatform.contracts.ClaimOutputContentParser;
import com.mtx.dataplatform.contracts.ClaimOutputSchema;
import com.mtx.dataplatform.contracts.example.OdsTaobaoShangouOrderRow;
import com.mtx.dataplatform.workerruntime.execution.ClaimOutputTypeWriter;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * {@code ODS_TAOBAO_SHANGOU_ORDER_V1} 输出类型的写入实现。
 *
 * <p>{@code shop_id} 允许 JSON null。本类不推导订单状态。</p>
 */
public final class OdsTaobaoShangouOrderOutputTypeWriter implements ClaimOutputTypeWriter {

    private static final List<String> BUSINESS_COLUMNS = List.of(
            "callback_type", "order_id", "source_app_id", "shop_id", "request_id", "source_event_at",
            "input_ref", "input_version", "input_content_type", "raw_payload_sha256");

    private final DorisTaobaoShangouOrderWriter dorisWriter;
    private final ObjectMapper mapper;

    public OdsTaobaoShangouOrderOutputTypeWriter(
            DorisTaobaoShangouOrderWriter dorisWriter, ObjectMapper mapper) {
        this.dorisWriter = Objects.requireNonNull(dorisWriter, "dorisWriter");
        this.mapper = Objects.requireNonNull(mapper, "mapper");
    }

    @Override
    public ClaimOutputSchema schema() {
        return OdsTaobaoShangouOrderRow.SCHEMA;
    }

    @Override
    public Set<String> nullableColumns() {
        return OdsTaobaoShangouOrderRow.NULLABLE_COLUMNS;
    }

    @Override
    public CanonicalRow parse(String outputContent, ClaimIdentity claimIdentity) {
        Objects.requireNonNull(claimIdentity, "claimIdentity");
        Map<String, String> values = ClaimOutputContentParser.parseSingleRowWithNullables(
                mapper, outputContent, OdsTaobaoShangouOrderRow.OUTPUT_TYPE,
                BUSINESS_COLUMNS, nullableColumns(), "ODS_TAOBAO_SHANGOU_ORDER");
        return new OdsTaobaoShangouOrderRow(
                claimIdentity.taskId(),
                claimIdentity.attemptId(),
                claimIdentity.fencingToken(),
                claimIdentity.claimGeneration(),
                values.get("callback_type"),
                values.get("order_id"),
                values.get("source_app_id"),
                values.get("shop_id"),
                values.get("request_id"),
                values.get("source_event_at"),
                values.get("input_ref"),
                values.get("input_version"),
                values.get("input_content_type"),
                values.get("raw_payload_sha256"));
    }

    @Override
    public ReadResult read(ClaimIdentity claimIdentity) {
        DorisTaobaoShangouOrderWriter.ReadResult existing = dorisWriter.read(
                claimIdentity.taskId(), claimIdentity.attemptId(),
                claimIdentity.fencingToken(), claimIdentity.claimGeneration());
        return existing.present() ? ReadResult.found(existing.row()) : ReadResult.notFound();
    }

    @Override
    public void insert(CanonicalRow row) {
        if (!(row instanceof OdsTaobaoShangouOrderRow orderRow)) {
            throw new IllegalArgumentException("ODS_TAOBAO_SHANGOU_ORDER_ROW_TYPE_MISMATCH");
        }
        dorisWriter.write(orderRow);
    }

    @Override
    public String physicalLocator(ClaimIdentity claimIdentity) {
        return "doris://data_platform_poc/" + schema().table() + "/"
                + claimIdentity.taskId() + "/" + claimIdentity.attemptId() + "/"
                + claimIdentity.fencingToken() + "/" + claimIdentity.claimGeneration();
    }
}
