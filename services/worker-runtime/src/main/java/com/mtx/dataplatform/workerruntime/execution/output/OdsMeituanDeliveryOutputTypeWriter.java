package com.mtx.dataplatform.workerruntime.execution.output;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.CanonicalRow;
import com.mtx.dataplatform.contracts.ClaimOutputContentParser;
import com.mtx.dataplatform.contracts.ClaimOutputSchema;
import com.mtx.dataplatform.contracts.example.OdsMeituanDeliveryRow;
import com.mtx.dataplatform.workerruntime.execution.ClaimOutputTypeWriter;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * {@code ODS_MEITUAN_DELIVERY_V1} 输出类型的写入实现。
 *
 * <p>{@code logistics_code} 允许 JSON null（来源未提供配送方式）。
 * {@code raw_logistics_status} 由行契约原样保存，本类不做履约状态转换。</p>
 */
@Component
@ConditionalOnProperty(prefix = "platform.doris", name = "enabled", havingValue = "true")
public final class OdsMeituanDeliveryOutputTypeWriter implements ClaimOutputTypeWriter {

    private static final List<String> BUSINESS_COLUMNS = List.of(
            "callback_type", "order_id", "source_app_id", "poi_code",
            "raw_logistics_status", "logistics_code",
            "logistics_status_at", "source_event_at",
            "input_ref", "input_version", "input_content_type", "raw_payload_sha256");

    private final DorisMeituanDeliveryWriter dorisWriter;
    private final ObjectMapper mapper;

    /**
     * Spring 装配入口。解析器使用独立 {@link ObjectMapper}，与改造前配置类行为一致，
     * 不依赖宿主应用可能被改写的全局 Jackson 配置。
     */
    @Autowired
    public OdsMeituanDeliveryOutputTypeWriter(DorisMeituanDeliveryWriter dorisWriter) {
        this(dorisWriter, new ObjectMapper());
    }

    public OdsMeituanDeliveryOutputTypeWriter(DorisMeituanDeliveryWriter dorisWriter, ObjectMapper mapper) {
        this.dorisWriter = Objects.requireNonNull(dorisWriter, "dorisWriter");
        this.mapper = Objects.requireNonNull(mapper, "mapper");
    }

    @Override
    public ClaimOutputSchema schema() {
        return OdsMeituanDeliveryRow.SCHEMA;
    }

    @Override
    public Set<String> nullableColumns() {
        return OdsMeituanDeliveryRow.NULLABLE_COLUMNS;
    }

    @Override
    public CanonicalRow parse(String outputContent, ClaimIdentity claimIdentity) {
        Objects.requireNonNull(claimIdentity, "claimIdentity");
        Map<String, String> values = ClaimOutputContentParser.parseSingleRowWithNullables(
                mapper, outputContent, OdsMeituanDeliveryRow.OUTPUT_TYPE,
                BUSINESS_COLUMNS, nullableColumns(), "ODS_MEITUAN_DELIVERY");
        return new OdsMeituanDeliveryRow(
                claimIdentity.taskId(),
                claimIdentity.attemptId(),
                claimIdentity.fencingToken(),
                claimIdentity.claimGeneration(),
                values.get("callback_type"),
                values.get("order_id"),
                values.get("source_app_id"),
                values.get("poi_code"),
                values.get("raw_logistics_status"),
                values.get("logistics_code"),
                values.get("logistics_status_at"),
                values.get("source_event_at"),
                values.get("input_ref"),
                values.get("input_version"),
                values.get("input_content_type"),
                values.get("raw_payload_sha256"));
    }

    @Override
    public ReadResult read(ClaimIdentity claimIdentity) {
        DorisMeituanDeliveryWriter.ReadResult existing = dorisWriter.read(
                claimIdentity.taskId(), claimIdentity.attemptId(),
                claimIdentity.fencingToken(), claimIdentity.claimGeneration());
        return existing.present() ? ReadResult.found(existing.row()) : ReadResult.notFound();
    }

    @Override
    public void insert(CanonicalRow row) {
        if (!(row instanceof OdsMeituanDeliveryRow deliveryRow)) {
            throw new IllegalArgumentException("ODS_MEITUAN_DELIVERY_ROW_TYPE_MISMATCH");
        }
        dorisWriter.write(deliveryRow);
    }

    @Override
    public String physicalLocator(ClaimIdentity claimIdentity) {
        return "doris://data_platform_poc/" + schema().table() + "/"
                + claimIdentity.taskId() + "/" + claimIdentity.attemptId() + "/"
                + claimIdentity.fencingToken() + "/" + claimIdentity.claimGeneration();
    }
}
