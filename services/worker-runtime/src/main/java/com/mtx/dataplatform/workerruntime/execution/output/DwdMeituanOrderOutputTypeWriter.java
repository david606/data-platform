package com.mtx.dataplatform.workerruntime.execution.output;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.CanonicalRow;
import com.mtx.dataplatform.contracts.ClaimOutputContentParser;
import com.mtx.dataplatform.contracts.ClaimOutputSchema;
import com.mtx.dataplatform.contracts.example.DwdMeituanOrderRow;
import com.mtx.dataplatform.workerruntime.execution.ClaimOutputTypeWriter;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * {@code DWD_MEITUAN_ORDER_V1} 输出类型的写入实现。
 *
 * <p>与 {@link OdsMeituanOrderOutputTypeWriter} 结构对称：声明可空列、解析正文、
 * 精确写入并按 Claim 身份读回确认。</p>
 *
 * <p><b>所有业务列在正文中必须是 JSON 字符串</b>（含 {@code item_count}）。
 * {@code ClaimOutputContentParser} 只接受 {@code isTextual()} 的值，非文本值会被判为字段缺失。</p>
 */
@Component
@ConditionalOnProperty(prefix = "platform.doris", name = "enabled", havingValue = "true")
public final class DwdMeituanOrderOutputTypeWriter implements ClaimOutputTypeWriter {

    /** 业务列（不含 Claim 四元组），顺序必须与 {@link DwdMeituanOrderRow} 的规范化字节顺序一致。 */
    private static final List<String> BUSINESS_COLUMNS = List.of(
            "order_id", "source_app_id", "poi_code", "poi_name",
            "raw_status", "order_status", "status_mapping_evidence", "raw_pay_type",
            "total_amount_yuan", "original_amount_yuan", "shipping_fee_yuan",
            "online_payment_cent", "poi_receive_cent",
            "logistics_fee_cent", "platform_service_fee_cent",
            "item_count", "order_created_at", "source_event_at", "source_updated_at",
            "source_task_id", "source_attempt_id", "source_raw_payload_sha256");

    private final DorisDwdMeituanOrderWriter dorisWriter;
    private final ObjectMapper mapper;

    /**
     * Spring 装配入口。解析器使用独立 {@link ObjectMapper}，与改造前配置类行为一致，
     * 不依赖宿主应用可能被改写的全局 Jackson 配置。
     */
    @Autowired
    public DwdMeituanOrderOutputTypeWriter(DorisDwdMeituanOrderWriter dorisWriter) {
        this(dorisWriter, new ObjectMapper());
    }

    public DwdMeituanOrderOutputTypeWriter(DorisDwdMeituanOrderWriter dorisWriter, ObjectMapper mapper) {
        this.dorisWriter = Objects.requireNonNull(dorisWriter, "dorisWriter");
        this.mapper = Objects.requireNonNull(mapper, "mapper");
    }

    @Override
    public ClaimOutputSchema schema() {
        return DwdMeituanOrderRow.SCHEMA;
    }

    /** 直接引用契约常量，避免「解析可空集合」与「Schema 可空声明」两处定义漂移。 */
    @Override
    public Set<String> nullableColumns() {
        return DwdMeituanOrderRow.NULLABLE_COLUMNS;
    }

    @Override
    public CanonicalRow parse(String outputContent, ClaimIdentity claimIdentity) {
        Objects.requireNonNull(claimIdentity, "claimIdentity");
        Map<String, String> values = ClaimOutputContentParser.parseSingleRowWithNullables(
                mapper, outputContent, DwdMeituanOrderRow.OUTPUT_TYPE,
                BUSINESS_COLUMNS, nullableColumns(), "DWD_MEITUAN_ORDER");
        return new DwdMeituanOrderRow(
                claimIdentity.taskId(),
                claimIdentity.attemptId(),
                claimIdentity.fencingToken(),
                claimIdentity.claimGeneration(),
                values.get("order_id"),
                values.get("source_app_id"),
                values.get("poi_code"),
                values.get("poi_name"),
                values.get("raw_status"),
                values.get("order_status"),
                values.get("status_mapping_evidence"),
                values.get("raw_pay_type"),
                values.get("total_amount_yuan"),
                values.get("original_amount_yuan"),
                values.get("shipping_fee_yuan"),
                parseCent(values.get("online_payment_cent"), "online_payment_cent"),
                parseCent(values.get("poi_receive_cent"), "poi_receive_cent"),
                parseCent(values.get("logistics_fee_cent"), "logistics_fee_cent"),
                parseCent(values.get("platform_service_fee_cent"), "platform_service_fee_cent"),
                parseItemCount(values.get("item_count")),
                values.get("order_created_at"),
                values.get("source_event_at"),
                values.get("source_updated_at"),
                values.get("source_task_id"),
                values.get("source_attempt_id"),
                values.get("source_raw_payload_sha256"));
    }

    @Override
    public ReadResult read(ClaimIdentity claimIdentity) {
        DorisDwdMeituanOrderWriter.ReadResult existing = dorisWriter.read(
                claimIdentity.taskId(), claimIdentity.attemptId(),
                claimIdentity.fencingToken(), claimIdentity.claimGeneration());
        return existing.present() ? ReadResult.found(existing.row()) : ReadResult.notFound();
    }

    @Override
    public void insert(CanonicalRow row) {
        if (!(row instanceof DwdMeituanOrderRow dwdRow)) {
            throw new IllegalArgumentException("DWD_MEITUAN_ORDER_ROW_TYPE_MISMATCH");
        }
        dorisWriter.write(dwdRow);
    }

    @Override
    public String physicalLocator(ClaimIdentity claimIdentity) {
        return "doris://data_platform_poc/" + schema().table() + "/"
                + claimIdentity.taskId() + "/" + claimIdentity.attemptId() + "/"
                + claimIdentity.fencingToken() + "/" + claimIdentity.claimGeneration();
    }

    /** 可空分值为 null；非 null 必须是整数文本。 */
    private static Long parseCent(String value, String column) {
        if (value == null) {
            return null;
        }
        try {
            return Long.parseLong(value.trim());
        } catch (NumberFormatException exception) {
            throw new IllegalArgumentException("DWD_MEITUAN_ORDER_CENT_INVALID:" + column, exception);
        }
    }

    private static int parseItemCount(String value) {
        try {
            return Integer.parseInt(value.trim());
        } catch (NumberFormatException exception) {
            throw new IllegalArgumentException("DWD_MEITUAN_ORDER_ITEM_COUNT_INVALID", exception);
        }
    }
}
