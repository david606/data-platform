package com.mtx.dataplatform.workerruntime.execution.output;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.CanonicalRow;
import com.mtx.dataplatform.contracts.ClaimOutputContentParser;
import com.mtx.dataplatform.contracts.ClaimOutputSchema;
import com.mtx.dataplatform.contracts.example.DwdTaobaoShangouOrderHeaderRow;
import com.mtx.dataplatform.workerruntime.execution.ClaimOutputTypeWriter;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

@Component
@ConditionalOnProperty(prefix = "platform.doris", name = "enabled", havingValue = "true")
public final class DwdTaobaoShangouOrderHeaderOutputTypeWriter implements ClaimOutputTypeWriter {

    private static final List<String> BUSINESS_COLUMNS = List.of(
            "order_id", "shop_id", "source_app_id", "raw_order_status",
            "status_mapping_rule", "status_mapping_evidence", "total_price_cent",
            "amount_unit", "amount_semantics", "amount_evidence", "join_rule",
            "source_217_dataset_version_id", "source_217_task_id", "source_217_attempt_id",
            "source_217_fencing_token", "source_217_claim_generation", "source_217_content_digest",
            "source_detail_dataset_version_id", "source_detail_task_id", "source_detail_attempt_id",
            "source_detail_fencing_token", "source_detail_claim_generation", "source_detail_content_digest");

    private final DorisDwdTaobaoShangouOrderHeaderWriter dorisWriter;
    private final ObjectMapper mapper;

    @Autowired
    public DwdTaobaoShangouOrderHeaderOutputTypeWriter(DorisDwdTaobaoShangouOrderHeaderWriter dorisWriter) {
        this(dorisWriter, new ObjectMapper());
    }

    public DwdTaobaoShangouOrderHeaderOutputTypeWriter(
            DorisDwdTaobaoShangouOrderHeaderWriter dorisWriter, ObjectMapper mapper) {
        this.dorisWriter = Objects.requireNonNull(dorisWriter, "dorisWriter");
        this.mapper = Objects.requireNonNull(mapper, "mapper");
    }

    @Override
    public ClaimOutputSchema schema() {
        return DwdTaobaoShangouOrderHeaderRow.SCHEMA;
    }

    @Override
    public Set<String> nullableColumns() {
        return DwdTaobaoShangouOrderHeaderRow.NULLABLE_COLUMNS;
    }

    @Override
    public CanonicalRow parse(String outputContent, ClaimIdentity claimIdentity) {
        Map<String, String> values = ClaimOutputContentParser.parseSingleRowWithNullables(
                mapper, outputContent, DwdTaobaoShangouOrderHeaderRow.OUTPUT_TYPE,
                BUSINESS_COLUMNS, nullableColumns(), "DWD_TAOBAO_SHANGOU_ORDER_HEADER");
        return new DwdTaobaoShangouOrderHeaderRow(
                claimIdentity.taskId(), claimIdentity.attemptId(),
                claimIdentity.fencingToken(), claimIdentity.claimGeneration(),
                values.get("order_id"), values.get("shop_id"), values.get("source_app_id"),
                values.get("raw_order_status"), values.get("status_mapping_rule"),
                values.get("status_mapping_evidence"), Long.parseLong(values.get("total_price_cent")),
                values.get("amount_unit"), values.get("amount_semantics"),
                values.get("amount_evidence"), values.get("join_rule"),
                values.get("source_217_dataset_version_id"), values.get("source_217_task_id"),
                values.get("source_217_attempt_id"), values.get("source_217_fencing_token"),
                values.get("source_217_claim_generation"), values.get("source_217_content_digest"),
                values.get("source_detail_dataset_version_id"), values.get("source_detail_task_id"),
                values.get("source_detail_attempt_id"), values.get("source_detail_fencing_token"),
                values.get("source_detail_claim_generation"), values.get("source_detail_content_digest"));
    }

    @Override
    public ReadResult read(ClaimIdentity claimIdentity) {
        DorisDwdTaobaoShangouOrderHeaderWriter.ReadResult existing = dorisWriter.read(
                claimIdentity.taskId(), claimIdentity.attemptId(),
                claimIdentity.fencingToken(), claimIdentity.claimGeneration());
        return existing.present() ? ReadResult.found(existing.row()) : ReadResult.notFound();
    }

    @Override
    public void insert(CanonicalRow row) {
        if (!(row instanceof DwdTaobaoShangouOrderHeaderRow headerRow)) {
            throw new IllegalArgumentException("DWD_TAOBAO_SHANGOU_ORDER_HEADER_ROW_TYPE_MISMATCH");
        }
        dorisWriter.write(headerRow);
    }

    @Override
    public String physicalLocator(ClaimIdentity claimIdentity) {
        return "doris://data_platform_poc/" + schema().table() + "/"
                + claimIdentity.taskId() + "/" + claimIdentity.attemptId() + "/"
                + claimIdentity.fencingToken() + "/" + claimIdentity.claimGeneration();
    }
}
