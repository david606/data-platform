package com.mtx.dataplatform.workerruntime.execution.output;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.CanonicalRow;
import com.mtx.dataplatform.contracts.ClaimOutputContentParser;
import com.mtx.dataplatform.contracts.ClaimOutputSchema;
import com.mtx.dataplatform.contracts.example.DwdFuiouRefundSourceRow;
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
public final class DwdFuiouRefundSourceOutputTypeWriter implements ClaimOutputTypeWriter {

    private static final List<String> BUSINESS_COLUMNS = List.of(
            "pay_ssn", "pay_tm", "mchnt_cd", "pay_state", "source_pay_ssn", "refund_tm", "refund_amt",
            "fy_settle", "pay_amt", "order_no", "order_association_kind",
            "original_dataset_version_id", "original_task_id", "original_attempt_id",
            "original_fencing_token", "original_claim_generation", "original_content_digest",
            "source_input_ref", "source_input_version", "source_raw_payload_sha256");

    private final DorisDwdFuiouRefundSourceWriter dorisWriter;
    private final ObjectMapper mapper;

    @Autowired
    public DwdFuiouRefundSourceOutputTypeWriter(DorisDwdFuiouRefundSourceWriter dorisWriter) {
        this(dorisWriter, new ObjectMapper());
    }

    public DwdFuiouRefundSourceOutputTypeWriter(
            DorisDwdFuiouRefundSourceWriter dorisWriter, ObjectMapper mapper) {
        this.dorisWriter = Objects.requireNonNull(dorisWriter, "dorisWriter");
        this.mapper = Objects.requireNonNull(mapper, "mapper");
    }

    @Override
    public ClaimOutputSchema schema() {
        return DwdFuiouRefundSourceRow.SCHEMA;
    }

    @Override
    public Set<String> nullableColumns() {
        return DwdFuiouRefundSourceRow.NULLABLE_COLUMNS;
    }

    @Override
    public CanonicalRow parse(String outputContent, ClaimIdentity claimIdentity) {
        Map<String, String> values = ClaimOutputContentParser.parseSingleRow(
                mapper, outputContent, DwdFuiouRefundSourceRow.OUTPUT_TYPE, BUSINESS_COLUMNS,
                "DWD_FUIOU_REFUND_SOURCE");
        return new DwdFuiouRefundSourceRow(
                claimIdentity.taskId(), claimIdentity.attemptId(),
                claimIdentity.fencingToken(), claimIdentity.claimGeneration(),
                values.get("pay_ssn"), values.get("pay_tm"), values.get("mchnt_cd"),
                values.get("pay_state"), values.get("source_pay_ssn"),
                values.get("refund_tm"), values.get("refund_amt"),
                values.get("fy_settle"), values.get("pay_amt"), values.get("order_no"),
                values.get("order_association_kind"), values.get("original_dataset_version_id"),
                values.get("original_task_id"), values.get("original_attempt_id"),
                values.get("original_fencing_token"), values.get("original_claim_generation"),
                values.get("original_content_digest"),
                values.get("source_input_ref"), values.get("source_input_version"),
                values.get("source_raw_payload_sha256"));
    }

    @Override
    public ReadResult read(ClaimIdentity claimIdentity) {
        DorisDwdFuiouRefundSourceWriter.ReadResult existing = dorisWriter.read(
                claimIdentity.taskId(), claimIdentity.attemptId(),
                claimIdentity.fencingToken(), claimIdentity.claimGeneration());
        return existing.present() ? ReadResult.found(existing.row()) : ReadResult.notFound();
    }

    @Override
    public void insert(CanonicalRow row) {
        if (!(row instanceof DwdFuiouRefundSourceRow refundRow)) {
            throw new IllegalArgumentException("DWD_FUIOU_REFUND_SOURCE_ROW_TYPE_MISMATCH");
        }
        dorisWriter.write(refundRow);
    }

    @Override
    public String physicalLocator(ClaimIdentity claimIdentity) {
        return "doris://data_platform_poc/" + schema().table() + "/"
                + claimIdentity.taskId() + "/" + claimIdentity.attemptId() + "/"
                + claimIdentity.fencingToken() + "/" + claimIdentity.claimGeneration();
    }
}
