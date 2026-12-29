package com.mtx.dataplatform.workerruntime.execution.output;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.CanonicalRow;
import com.mtx.dataplatform.contracts.ClaimOutputContentParser;
import com.mtx.dataplatform.contracts.ClaimOutputSchema;
import com.mtx.dataplatform.contracts.example.DwdFuiouPaymentSourceRow;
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
public final class DwdFuiouPaymentSourceOutputTypeWriter implements ClaimOutputTypeWriter {

    private static final List<String> BUSINESS_COLUMNS = List.of(
            "pay_ssn", "pay_tm", "mchnt_cd", "pay_state", "fy_settle", "pay_amt", "order_no",
            "order_association_kind", "source_input_ref", "source_input_version", "source_raw_payload_sha256");

    private final DorisDwdFuiouPaymentSourceWriter dorisWriter;
    private final ObjectMapper mapper;

    @Autowired
    public DwdFuiouPaymentSourceOutputTypeWriter(DorisDwdFuiouPaymentSourceWriter dorisWriter) {
        this(dorisWriter, new ObjectMapper());
    }

    public DwdFuiouPaymentSourceOutputTypeWriter(
            DorisDwdFuiouPaymentSourceWriter dorisWriter, ObjectMapper mapper) {
        this.dorisWriter = Objects.requireNonNull(dorisWriter, "dorisWriter");
        this.mapper = Objects.requireNonNull(mapper, "mapper");
    }

    @Override
    public ClaimOutputSchema schema() {
        return DwdFuiouPaymentSourceRow.SCHEMA;
    }

    @Override
    public Set<String> nullableColumns() {
        return DwdFuiouPaymentSourceRow.NULLABLE_COLUMNS;
    }

    @Override
    public CanonicalRow parse(String outputContent, ClaimIdentity claimIdentity) {
        Map<String, String> values = ClaimOutputContentParser.parseSingleRow(
                mapper, outputContent, DwdFuiouPaymentSourceRow.OUTPUT_TYPE, BUSINESS_COLUMNS,
                "DWD_FUIOU_PAYMENT_SOURCE");
        return new DwdFuiouPaymentSourceRow(
                claimIdentity.taskId(), claimIdentity.attemptId(),
                claimIdentity.fencingToken(), claimIdentity.claimGeneration(),
                values.get("pay_ssn"), values.get("pay_tm"), values.get("mchnt_cd"),
                values.get("pay_state"), values.get("fy_settle"), values.get("pay_amt"),
                values.get("order_no"), values.get("order_association_kind"),
                values.get("source_input_ref"), values.get("source_input_version"),
                values.get("source_raw_payload_sha256"));
    }

    @Override
    public ReadResult read(ClaimIdentity claimIdentity) {
        DorisDwdFuiouPaymentSourceWriter.ReadResult existing = dorisWriter.read(
                claimIdentity.taskId(), claimIdentity.attemptId(),
                claimIdentity.fencingToken(), claimIdentity.claimGeneration());
        return existing.present() ? ReadResult.found(existing.row()) : ReadResult.notFound();
    }

    @Override
    public void insert(CanonicalRow row) {
        if (!(row instanceof DwdFuiouPaymentSourceRow paymentRow)) {
            throw new IllegalArgumentException("DWD_FUIOU_PAYMENT_SOURCE_ROW_TYPE_MISMATCH");
        }
        dorisWriter.write(paymentRow);
    }

    @Override
    public String physicalLocator(ClaimIdentity claimIdentity) {
        return "doris://data_platform_poc/" + schema().table() + "/"
                + claimIdentity.taskId() + "/" + claimIdentity.attemptId() + "/"
                + claimIdentity.fencingToken() + "/" + claimIdentity.claimGeneration();
    }
}
