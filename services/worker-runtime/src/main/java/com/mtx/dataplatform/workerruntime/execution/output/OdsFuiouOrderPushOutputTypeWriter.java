package com.mtx.dataplatform.workerruntime.execution.output;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.CanonicalRow;
import com.mtx.dataplatform.contracts.ClaimOutputContentParser;
import com.mtx.dataplatform.contracts.ClaimOutputSchema;
import com.mtx.dataplatform.contracts.example.OdsFuiouOrderPushRow;
import com.mtx.dataplatform.workerruntime.execution.ClaimOutputTypeWriter;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * {@code ODS_FUIOU_ORDER_PUSH_V1} 输出类型的写入实现。
 */
public final class OdsFuiouOrderPushOutputTypeWriter implements ClaimOutputTypeWriter {

    private static final List<String> BUSINESS_COLUMNS = List.of(
            "order_no", "order_type", "push_type", "rec_upd_tm", "mchnt_cd",
            "input_ref", "input_version", "input_content_type", "raw_payload_sha256");

    private final DorisFuiouOrderPushWriter dorisWriter;
    private final ObjectMapper mapper;

    public OdsFuiouOrderPushOutputTypeWriter(
            DorisFuiouOrderPushWriter dorisWriter, ObjectMapper mapper) {
        this.dorisWriter = Objects.requireNonNull(dorisWriter, "dorisWriter");
        this.mapper = Objects.requireNonNull(mapper, "mapper");
    }

    @Override
    public ClaimOutputSchema schema() {
        return OdsFuiouOrderPushRow.SCHEMA;
    }

    @Override
    public Set<String> nullableColumns() {
        return OdsFuiouOrderPushRow.NULLABLE_COLUMNS;
    }

    @Override
    public CanonicalRow parse(String outputContent, ClaimIdentity claimIdentity) {
        Objects.requireNonNull(claimIdentity, "claimIdentity");
        Map<String, String> values = ClaimOutputContentParser.parseSingleRow(
                mapper, outputContent, OdsFuiouOrderPushRow.OUTPUT_TYPE,
                BUSINESS_COLUMNS, "ODS_FUIOU_ORDER_PUSH");
        return new OdsFuiouOrderPushRow(
                claimIdentity.taskId(),
                claimIdentity.attemptId(),
                claimIdentity.fencingToken(),
                claimIdentity.claimGeneration(),
                values.get("order_no"),
                values.get("order_type"),
                values.get("push_type"),
                values.get("rec_upd_tm"),
                values.get("mchnt_cd"),
                values.get("input_ref"),
                values.get("input_version"),
                values.get("input_content_type"),
                values.get("raw_payload_sha256"));
    }

    @Override
    public ReadResult read(ClaimIdentity claimIdentity) {
        DorisFuiouOrderPushWriter.ReadResult existing = dorisWriter.read(
                claimIdentity.taskId(), claimIdentity.attemptId(),
                claimIdentity.fencingToken(), claimIdentity.claimGeneration());
        return existing.present() ? ReadResult.found(existing.row()) : ReadResult.notFound();
    }

    @Override
    public void insert(CanonicalRow row) {
        if (!(row instanceof OdsFuiouOrderPushRow orderRow)) {
            throw new IllegalArgumentException("ODS_FUIOU_ORDER_PUSH_ROW_TYPE_MISMATCH");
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
