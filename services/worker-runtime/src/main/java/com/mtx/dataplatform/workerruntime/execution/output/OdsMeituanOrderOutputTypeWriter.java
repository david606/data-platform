package com.mtx.dataplatform.workerruntime.execution.output;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.CanonicalRow;
import com.mtx.dataplatform.contracts.ClaimOutputContentParser;
import com.mtx.dataplatform.contracts.ClaimOutputSchema;
import com.mtx.dataplatform.contracts.example.OdsMeituanOrderRow;
import com.mtx.dataplatform.workerruntime.execution.ClaimOutputTypeWriter;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * {@code ODS_MEITUAN_ORDER_V1} 输出类型的写入实现。
 *
 * <p>本类是仓库内第一个声明可空列的 {@link ClaimOutputTypeWriter}：它覆盖
 * {@link #nullableColumns()}，因此适配器会用可空入口解析正文，允许
 * {@code OdsMeituanOrderRow.NULLABLE_COLUMNS} 中的列取 JSON {@code null}。
 * 其余列仍走严格规则（必须存在、文本、非空白）。</p>
 *
 * <p><b>可空列为什么必须由本类型显式声明</b>：{@code poiReceiveDetail} 与 {@code utime}
 * 在来源报文中可能整体缺失。若把缺失值写成 {@code "0"} 或空串，下游无法区分
 * 「来源未提供」与「来源给了 0」，会直接污染业务口径。</p>
 */
@Component
@ConditionalOnProperty(prefix = "platform.doris", name = "enabled", havingValue = "true")
public final class OdsMeituanOrderOutputTypeWriter implements ClaimOutputTypeWriter {

    /** 业务列（不含 Claim 四元组），顺序必须与 {@link OdsMeituanOrderRow} 的规范化字节顺序一致。 */
    private static final List<String> BUSINESS_COLUMNS = List.of(
            "callback_type", "order_id", "source_app_id", "poi_code", "poi_name",
            "raw_status", "raw_pay_type",
            "total_amount_yuan", "original_amount_yuan", "shipping_fee_yuan",
            "online_payment_cent", "poi_receive_cent",
            "logistics_fee_cent", "platform_service_fee_cent",
            "item_count", "order_created_at", "source_event_at", "source_updated_at",
            "input_ref", "input_version", "input_content_type", "raw_payload_sha256");

    private final DorisMeituanOrderWriter dorisWriter;
    private final ObjectMapper mapper;

    /**
     * Spring 装配入口。解析器使用独立 {@link ObjectMapper}，与改造前配置类行为一致，
     * 不依赖宿主应用可能被改写的全局 Jackson 配置。
     */
    @Autowired
    public OdsMeituanOrderOutputTypeWriter(DorisMeituanOrderWriter dorisWriter) {
        this(dorisWriter, new ObjectMapper());
    }

    public OdsMeituanOrderOutputTypeWriter(DorisMeituanOrderWriter dorisWriter, ObjectMapper mapper) {
        this.dorisWriter = Objects.requireNonNull(dorisWriter, "dorisWriter");
        this.mapper = Objects.requireNonNull(mapper, "mapper");
    }

    @Override
    public ClaimOutputSchema schema() {
        return OdsMeituanOrderRow.SCHEMA;
    }

    /**
     * 声明可空业务列。
     *
     * <p>直接引用契约的常量，避免「解析可空集合」与「Schema 可空声明」两处定义漂移。</p>
     */
    @Override
    public Set<String> nullableColumns() {
        return OdsMeituanOrderRow.NULLABLE_COLUMNS;
    }

    @Override
    public CanonicalRow parse(String outputContent, ClaimIdentity claimIdentity) {
        Objects.requireNonNull(claimIdentity, "claimIdentity");
        Map<String, String> values = ClaimOutputContentParser.parseSingleRowWithNullables(
                mapper, outputContent, OdsMeituanOrderRow.OUTPUT_TYPE,
                BUSINESS_COLUMNS, nullableColumns(), "ODS_MEITUAN_ORDER");
        return new OdsMeituanOrderRow(
                claimIdentity.taskId(),
                claimIdentity.attemptId(),
                claimIdentity.fencingToken(),
                claimIdentity.claimGeneration(),
                values.get("callback_type"),
                values.get("order_id"),
                values.get("source_app_id"),
                values.get("poi_code"),
                values.get("poi_name"),
                values.get("raw_status"),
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
                values.get("input_ref"),
                values.get("input_version"),
                values.get("input_content_type"),
                values.get("raw_payload_sha256"));
    }

    @Override
    public ReadResult read(ClaimIdentity claimIdentity) {
        DorisMeituanOrderWriter.ReadResult existing = dorisWriter.read(
                claimIdentity.taskId(), claimIdentity.attemptId(),
                claimIdentity.fencingToken(), claimIdentity.claimGeneration());
        return existing.present() ? ReadResult.found(existing.row()) : ReadResult.notFound();
    }

    @Override
    public void insert(CanonicalRow row) {
        if (!(row instanceof OdsMeituanOrderRow orderRow)) {
            throw new IllegalArgumentException("ODS_MEITUAN_ORDER_ROW_TYPE_MISMATCH");
        }
        dorisWriter.write(orderRow);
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
            throw new IllegalArgumentException("ODS_MEITUAN_ORDER_CENT_INVALID:" + column, exception);
        }
    }

    private static int parseItemCount(String value) {
        try {
            return Integer.parseInt(value.trim());
        } catch (NumberFormatException exception) {
            throw new IllegalArgumentException("ODS_MEITUAN_ORDER_ITEM_COUNT_INVALID", exception);
        }
    }
}
