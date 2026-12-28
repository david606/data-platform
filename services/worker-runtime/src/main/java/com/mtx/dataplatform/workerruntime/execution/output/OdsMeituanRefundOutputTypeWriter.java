package com.mtx.dataplatform.workerruntime.execution.output;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.CanonicalRow;
import com.mtx.dataplatform.contracts.ClaimOutputContentParser;
import com.mtx.dataplatform.contracts.ClaimOutputSchema;
import com.mtx.dataplatform.contracts.example.OdsMeituanRefundRow;
import com.mtx.dataplatform.workerruntime.execution.ClaimOutputTypeWriter;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * {@code ODS_MEITUAN_REFUND_V1} 输出类型的写入实现。
 *
 * <p>{@code refund_amount_yuan} 允许 JSON null（来源 money 空串）。agree 原文由行契约保存，
 * 本类不做到账状态转换。</p>
 */
@Component
@ConditionalOnProperty(prefix = "platform.doris", name = "enabled", havingValue = "true")
public final class OdsMeituanRefundOutputTypeWriter implements ClaimOutputTypeWriter {

    private static final List<String> BUSINESS_COLUMNS = List.of(
            "callback_type", "refund_id", "order_id", "source_app_id", "poi_code",
            "raw_notify_type", "raw_res_type", "refund_amount_yuan",
            "refund_created_at", "source_event_at",
            "input_ref", "input_version", "input_content_type", "raw_payload_sha256");

    private final DorisMeituanRefundWriter dorisWriter;
    private final ObjectMapper mapper;

    /**
     * Spring 装配入口。解析器使用独立 {@link ObjectMapper}，与改造前配置类行为一致，
     * 不依赖宿主应用可能被改写的全局 Jackson 配置。
     */
    @Autowired
    public OdsMeituanRefundOutputTypeWriter(DorisMeituanRefundWriter dorisWriter) {
        this(dorisWriter, new ObjectMapper());
    }

    public OdsMeituanRefundOutputTypeWriter(DorisMeituanRefundWriter dorisWriter, ObjectMapper mapper) {
        this.dorisWriter = Objects.requireNonNull(dorisWriter, "dorisWriter");
        this.mapper = Objects.requireNonNull(mapper, "mapper");
    }

    @Override
    public ClaimOutputSchema schema() {
        return OdsMeituanRefundRow.SCHEMA;
    }

    @Override
    public Set<String> nullableColumns() {
        return OdsMeituanRefundRow.NULLABLE_COLUMNS;
    }

    @Override
    public CanonicalRow parse(String outputContent, ClaimIdentity claimIdentity) {
        Objects.requireNonNull(claimIdentity, "claimIdentity");
        Map<String, String> values = ClaimOutputContentParser.parseSingleRowWithNullables(
                mapper, outputContent, OdsMeituanRefundRow.OUTPUT_TYPE,
                BUSINESS_COLUMNS, nullableColumns(), "ODS_MEITUAN_REFUND");
        return new OdsMeituanRefundRow(
                claimIdentity.taskId(),
                claimIdentity.attemptId(),
                claimIdentity.fencingToken(),
                claimIdentity.claimGeneration(),
                values.get("callback_type"),
                values.get("refund_id"),
                values.get("order_id"),
                values.get("source_app_id"),
                values.get("poi_code"),
                values.get("raw_notify_type"),
                values.get("raw_res_type"),
                values.get("refund_amount_yuan"),
                values.get("refund_created_at"),
                values.get("source_event_at"),
                values.get("input_ref"),
                values.get("input_version"),
                values.get("input_content_type"),
                values.get("raw_payload_sha256"));
    }

    @Override
    public ReadResult read(ClaimIdentity claimIdentity) {
        DorisMeituanRefundWriter.ReadResult existing = dorisWriter.read(
                claimIdentity.taskId(), claimIdentity.attemptId(),
                claimIdentity.fencingToken(), claimIdentity.claimGeneration());
        return existing.present() ? ReadResult.found(existing.row()) : ReadResult.notFound();
    }

    @Override
    public void insert(CanonicalRow row) {
        if (!(row instanceof OdsMeituanRefundRow refundRow)) {
            throw new IllegalArgumentException("ODS_MEITUAN_REFUND_ROW_TYPE_MISMATCH");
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
