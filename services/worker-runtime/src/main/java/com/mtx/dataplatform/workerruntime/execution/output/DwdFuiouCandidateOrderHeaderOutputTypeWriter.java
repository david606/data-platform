package com.mtx.dataplatform.workerruntime.execution.output;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.CanonicalRow;
import com.mtx.dataplatform.contracts.ClaimOutputContentParser;
import com.mtx.dataplatform.contracts.ClaimOutputSchema;
import com.mtx.dataplatform.contracts.example.DwdFuiouCandidateOrderHeaderRow;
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
public final class DwdFuiouCandidateOrderHeaderOutputTypeWriter implements ClaimOutputTypeWriter {

    private static final List<String> BUSINESS_COLUMNS = List.of(
            "order_no", "shop_id", "mchnt_cd", "source_order_type", "channel_type", "push_type",
            "raw_order_state", "order_amt", "pay_amt", "amount_unit", "crt_tm", "time_epoch",
            "dine_in_rule", "ods_dataset_version_id", "ods_content_digest");

    private final DorisDwdFuiouCandidateOrderHeaderWriter dorisWriter;
    private final ObjectMapper mapper;

    @Autowired
    public DwdFuiouCandidateOrderHeaderOutputTypeWriter(DorisDwdFuiouCandidateOrderHeaderWriter dorisWriter) {
        this(dorisWriter, new ObjectMapper());
    }

    public DwdFuiouCandidateOrderHeaderOutputTypeWriter(
            DorisDwdFuiouCandidateOrderHeaderWriter dorisWriter, ObjectMapper mapper) {
        this.dorisWriter = Objects.requireNonNull(dorisWriter, "dorisWriter");
        this.mapper = Objects.requireNonNull(mapper, "mapper");
    }

    @Override
    public ClaimOutputSchema schema() {
        return DwdFuiouCandidateOrderHeaderRow.SCHEMA;
    }

    @Override
    public Set<String> nullableColumns() {
        return DwdFuiouCandidateOrderHeaderRow.NULLABLE_COLUMNS;
    }

    @Override
    public CanonicalRow parse(String outputContent, ClaimIdentity claimIdentity) {
        Map<String, String> values = ClaimOutputContentParser.parseSingleRowWithNullables(
                mapper, outputContent, DwdFuiouCandidateOrderHeaderRow.OUTPUT_TYPE,
                BUSINESS_COLUMNS, nullableColumns(), "DWD_FUIOU_CANDIDATE_ORDER_HEADER");
        return new DwdFuiouCandidateOrderHeaderRow(
                claimIdentity.taskId(), claimIdentity.attemptId(),
                claimIdentity.fencingToken(), claimIdentity.claimGeneration(),
                values.get("order_no"), values.get("shop_id"), values.get("mchnt_cd"),
                values.get("source_order_type"), values.get("channel_type"),
                values.get("push_type"), values.get("raw_order_state"),
                values.get("order_amt"), values.get("pay_amt"), values.get("amount_unit"),
                values.get("crt_tm"), values.get("time_epoch"), values.get("dine_in_rule"),
                values.get("ods_dataset_version_id"), values.get("ods_content_digest"));
    }

    @Override
    public ReadResult read(ClaimIdentity claimIdentity) {
        DorisDwdFuiouCandidateOrderHeaderWriter.ReadResult existing = dorisWriter.read(
                claimIdentity.taskId(), claimIdentity.attemptId(),
                claimIdentity.fencingToken(), claimIdentity.claimGeneration());
        return existing.present() ? ReadResult.found(existing.row()) : ReadResult.notFound();
    }

    @Override
    public void insert(CanonicalRow row) {
        if (!(row instanceof DwdFuiouCandidateOrderHeaderRow headerRow)) {
            throw new IllegalArgumentException("DWD_FUIOU_CANDIDATE_ORDER_HEADER_ROW_TYPE_MISMATCH");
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
