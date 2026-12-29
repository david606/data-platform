package com.mtx.dataplatform.workerruntime.execution.output;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.CanonicalRow;
import com.mtx.dataplatform.contracts.ClaimOutputContentParser;
import com.mtx.dataplatform.contracts.ClaimOutputSchema;
import com.mtx.dataplatform.contracts.example.OdsFuiouPaymentPushRow;
import com.mtx.dataplatform.workerruntime.execution.ClaimOutputTypeWriter;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * {@code ODS_FUIOU_PAYMENT_PUSH_V1} 输出类型的写入实现。
 */
@Component
@ConditionalOnProperty(prefix = "platform.doris", name = "enabled", havingValue = "true")
public final class OdsFuiouPaymentPushOutputTypeWriter implements ClaimOutputTypeWriter {

    private static final List<String> BUSINESS_COLUMNS = List.of(
            "pay_ssn", "pay_tm", "mchnt_cd", "pay_state", "source_pay_ssn", "refund_tm", "refund_amt",
            "fy_settle", "acnt_no_info_list", "pay_amt", "order_no", "raw_json",
            "input_ref", "input_version", "input_content_type", "raw_payload_sha256");

    private final DorisFuiouPaymentPushWriter dorisWriter;
    private final ObjectMapper mapper;

    @Autowired
    public OdsFuiouPaymentPushOutputTypeWriter(DorisFuiouPaymentPushWriter dorisWriter) {
        this(dorisWriter, new ObjectMapper());
    }

    public OdsFuiouPaymentPushOutputTypeWriter(
            DorisFuiouPaymentPushWriter dorisWriter, ObjectMapper mapper) {
        this.dorisWriter = Objects.requireNonNull(dorisWriter, "dorisWriter");
        this.mapper = Objects.requireNonNull(mapper, "mapper");
    }

    @Override
    public ClaimOutputSchema schema() {
        return OdsFuiouPaymentPushRow.SCHEMA;
    }

    @Override
    public Set<String> nullableColumns() {
        return OdsFuiouPaymentPushRow.NULLABLE_COLUMNS;
    }

    @Override
    public CanonicalRow parse(String outputContent, ClaimIdentity claimIdentity) {
        Objects.requireNonNull(claimIdentity, "claimIdentity");
        Map<String, String> values = ClaimOutputContentParser.parseSingleRowWithNullables(
                mapper, outputContent, OdsFuiouPaymentPushRow.OUTPUT_TYPE,
                BUSINESS_COLUMNS, OdsFuiouPaymentPushRow.NULLABLE_COLUMNS, "ODS_FUIOU_PAYMENT_PUSH");
        return new OdsFuiouPaymentPushRow(
                claimIdentity.taskId(),
                claimIdentity.attemptId(),
                claimIdentity.fencingToken(),
                claimIdentity.claimGeneration(),
                values.get("pay_ssn"),
                values.get("pay_tm"),
                values.get("mchnt_cd"),
                values.get("pay_state"),
                values.get("source_pay_ssn"),
                values.get("refund_tm"),
                values.get("refund_amt"),
                values.get("fy_settle"),
                values.get("acnt_no_info_list"),
                values.get("pay_amt"),
                values.get("order_no"),
                values.get("raw_json"),
                values.get("input_ref"),
                values.get("input_version"),
                values.get("input_content_type"),
                values.get("raw_payload_sha256"));
    }

    @Override
    public ReadResult read(ClaimIdentity claimIdentity) {
        DorisFuiouPaymentPushWriter.ReadResult existing = dorisWriter.read(
                claimIdentity.taskId(), claimIdentity.attemptId(),
                claimIdentity.fencingToken(), claimIdentity.claimGeneration());
        return existing.present() ? ReadResult.found(existing.row()) : ReadResult.notFound();
    }

    @Override
    public void insert(CanonicalRow row) {
        if (!(row instanceof OdsFuiouPaymentPushRow paymentRow)) {
            throw new IllegalArgumentException("ODS_FUIOU_PAYMENT_PUSH_ROW_TYPE_MISMATCH");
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
