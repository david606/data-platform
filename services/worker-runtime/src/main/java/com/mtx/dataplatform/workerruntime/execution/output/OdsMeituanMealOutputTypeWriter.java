package com.mtx.dataplatform.workerruntime.execution.output;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.CanonicalRow;
import com.mtx.dataplatform.contracts.ClaimOutputContentParser;
import com.mtx.dataplatform.contracts.ClaimOutputSchema;
import com.mtx.dataplatform.contracts.example.OdsMeituanMealRow;
import com.mtx.dataplatform.workerruntime.execution.ClaimOutputTypeWriter;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * {@code ODS_MEITUAN_MEAL_V1} 输出类型的写入实现。
 *
 * <p>855 专属列与 969 专属列允许 JSON null。本类不把 855 / 969 合并为同一履约状态。</p>
 */
@Component
@ConditionalOnProperty(prefix = "platform.doris", name = "enabled", havingValue = "true")
public final class OdsMeituanMealOutputTypeWriter implements ClaimOutputTypeWriter {

    private static final List<String> BUSINESS_COLUMNS = List.of(
            "callback_type", "order_id", "source_app_id", "poi_code",
            "food_done_status", "on_time_status", "not_on_time_reason_type", "meal_updated_at",
            "raw_source", "wm_order_id_view", "source_event_at",
            "input_ref", "input_version", "input_content_type", "raw_payload_sha256");

    private final DorisMeituanMealWriter dorisWriter;
    private final ObjectMapper mapper;

    /**
     * Spring 装配入口。解析器使用独立 {@link ObjectMapper}，与改造前配置类行为一致，
     * 不依赖宿主应用可能被改写的全局 Jackson 配置。
     */
    @Autowired
    public OdsMeituanMealOutputTypeWriter(DorisMeituanMealWriter dorisWriter) {
        this(dorisWriter, new ObjectMapper());
    }

    public OdsMeituanMealOutputTypeWriter(DorisMeituanMealWriter dorisWriter, ObjectMapper mapper) {
        this.dorisWriter = Objects.requireNonNull(dorisWriter, "dorisWriter");
        this.mapper = Objects.requireNonNull(mapper, "mapper");
    }

    @Override
    public ClaimOutputSchema schema() {
        return OdsMeituanMealRow.SCHEMA;
    }

    @Override
    public Set<String> nullableColumns() {
        return OdsMeituanMealRow.NULLABLE_COLUMNS;
    }

    @Override
    public CanonicalRow parse(String outputContent, ClaimIdentity claimIdentity) {
        Objects.requireNonNull(claimIdentity, "claimIdentity");
        Map<String, String> values = ClaimOutputContentParser.parseSingleRowWithNullables(
                mapper, outputContent, OdsMeituanMealRow.OUTPUT_TYPE,
                BUSINESS_COLUMNS, nullableColumns(), "ODS_MEITUAN_MEAL");
        return new OdsMeituanMealRow(
                claimIdentity.taskId(),
                claimIdentity.attemptId(),
                claimIdentity.fencingToken(),
                claimIdentity.claimGeneration(),
                values.get("callback_type"),
                values.get("order_id"),
                values.get("source_app_id"),
                values.get("poi_code"),
                values.get("food_done_status"),
                values.get("on_time_status"),
                values.get("not_on_time_reason_type"),
                values.get("meal_updated_at"),
                values.get("raw_source"),
                values.get("wm_order_id_view"),
                values.get("source_event_at"),
                values.get("input_ref"),
                values.get("input_version"),
                values.get("input_content_type"),
                values.get("raw_payload_sha256"));
    }

    @Override
    public ReadResult read(ClaimIdentity claimIdentity) {
        DorisMeituanMealWriter.ReadResult existing = dorisWriter.read(
                claimIdentity.taskId(), claimIdentity.attemptId(),
                claimIdentity.fencingToken(), claimIdentity.claimGeneration());
        return existing.present() ? ReadResult.found(existing.row()) : ReadResult.notFound();
    }

    @Override
    public void insert(CanonicalRow row) {
        if (!(row instanceof OdsMeituanMealRow mealRow)) {
            throw new IllegalArgumentException("ODS_MEITUAN_MEAL_ROW_TYPE_MISMATCH");
        }
        dorisWriter.write(mealRow);
    }

    @Override
    public String physicalLocator(ClaimIdentity claimIdentity) {
        return "doris://data_platform_poc/" + schema().table() + "/"
                + claimIdentity.taskId() + "/" + claimIdentity.attemptId() + "/"
                + claimIdentity.fencingToken() + "/" + claimIdentity.claimGeneration();
    }
}
