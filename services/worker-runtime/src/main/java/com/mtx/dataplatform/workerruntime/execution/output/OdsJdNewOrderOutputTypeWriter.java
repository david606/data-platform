package com.mtx.dataplatform.workerruntime.execution.output;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.CanonicalRow;
import com.mtx.dataplatform.contracts.ClaimOutputContentParser;
import com.mtx.dataplatform.contracts.ClaimOutputSchema;
import com.mtx.dataplatform.contracts.example.OdsJdNewOrderRow;
import com.mtx.dataplatform.workerruntime.execution.ClaimOutputTypeWriter;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * {@code ODS_JD_NEW_ORDER_V1} 输出类型的写入实现。
 */
@Component
@ConditionalOnProperty(prefix = "platform.doris", name = "enabled", havingValue = "true")
public final class OdsJdNewOrderOutputTypeWriter implements ClaimOutputTypeWriter {

    private static final List<String> BUSINESS_COLUMNS = List.of(
            "bill_id", "source_status", "source_timestamp", "message_type", "app_key", "encrypted",
            "input_ref", "input_version", "input_content_type", "raw_payload_sha256");

    private final DorisJdNewOrderWriter dorisWriter;
    private final ObjectMapper mapper;

    @Autowired
    public OdsJdNewOrderOutputTypeWriter(DorisJdNewOrderWriter dorisWriter) {
        this(dorisWriter, new ObjectMapper());
    }

    public OdsJdNewOrderOutputTypeWriter(
            DorisJdNewOrderWriter dorisWriter, ObjectMapper mapper) {
        this.dorisWriter = Objects.requireNonNull(dorisWriter, "dorisWriter");
        this.mapper = Objects.requireNonNull(mapper, "mapper");
    }

    @Override
    public ClaimOutputSchema schema() {
        return OdsJdNewOrderRow.SCHEMA;
    }

    @Override
    public Set<String> nullableColumns() {
        return OdsJdNewOrderRow.NULLABLE_COLUMNS;
    }

    @Override
    public CanonicalRow parse(String outputContent, ClaimIdentity claimIdentity) {
        Objects.requireNonNull(claimIdentity, "claimIdentity");
        Map<String, String> values = ClaimOutputContentParser.parseSingleRow(
                mapper, outputContent, OdsJdNewOrderRow.OUTPUT_TYPE,
                BUSINESS_COLUMNS, "ODS_JD_NEW_ORDER");
        return new OdsJdNewOrderRow(
                claimIdentity.taskId(),
                claimIdentity.attemptId(),
                claimIdentity.fencingToken(),
                claimIdentity.claimGeneration(),
                values.get("bill_id"),
                values.get("source_status"),
                values.get("source_timestamp"),
                values.get("message_type"),
                values.get("app_key"),
                values.get("encrypted"),
                values.get("input_ref"),
                values.get("input_version"),
                values.get("input_content_type"),
                values.get("raw_payload_sha256"));
    }

    @Override
    public ReadResult read(ClaimIdentity claimIdentity) {
        DorisJdNewOrderWriter.ReadResult existing = dorisWriter.read(
                claimIdentity.taskId(), claimIdentity.attemptId(),
                claimIdentity.fencingToken(), claimIdentity.claimGeneration());
        return existing.present() ? ReadResult.found(existing.row()) : ReadResult.notFound();
    }

    @Override
    public void insert(CanonicalRow row) {
        if (!(row instanceof OdsJdNewOrderRow orderRow)) {
            throw new IllegalArgumentException("ODS_JD_NEW_ORDER_ROW_TYPE_MISMATCH");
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
