package com.mtx.dataplatform.workerruntime.execution.output;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.CanonicalRow;
import com.mtx.dataplatform.contracts.ClaimOutputContentParser;
import com.mtx.dataplatform.contracts.ClaimOutputSchema;
import com.mtx.dataplatform.contracts.example.DwsMeituanOrderStatusDailyRow;
import com.mtx.dataplatform.workerruntime.execution.ClaimOutputTypeWriter;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * {@code DWS_MEITUAN_ORDER_STATUS_DAILY_V1} 输出类型的写入实现。
 *
 * <p>与 {@link DimMeituanOrderStatusOutputTypeWriter} 结构对称，差别只在列集合与
 * 「9 个计数列需要从文本解析为 {@code long}」。</p>
 *
 * <p><b>走严格解析入口 {@code parseSingleRow}</b>：本类型零可空列（零贡献行直接失败、
 * 不产出行，因此 {@code latest_source_event_at} 恒有值），不需要可空入口。
 * 若误用可空入口，会把「字段缺失」静默变成 NULL，掩盖上游漏字段。</p>
 *
 * <p><b>所有业务列在正文中必须是 JSON 字符串</b>（含 9 个计数列）：
 * {@code ClaimOutputContentParser} 只接受 {@code isTextual()} 的值，非文本值会被判为字段缺失。</p>
 */
@Component
@ConditionalOnProperty(prefix = "platform.doris", name = "enabled", havingValue = "true")
public final class DwsMeituanOrderStatusDailyOutputTypeWriter implements ClaimOutputTypeWriter {

    /** 业务列（不含 Claim 四元组），顺序必须与 {@link DwsMeituanOrderStatusDailyRow} 的规范化字节顺序一致。 */
    private static final List<String> BUSINESS_COLUMNS = List.of(
            "stat_date", "aggregate_rule_version",
            "dwd_row_count", "order_count_total",
            "order_count_accepted", "order_count_completed", "order_count_cancelled",
            "order_count_unverified", "order_count_unknown",
            "order_count_business_usable", "order_count_not_business_usable",
            "latest_source_event_at", "source_evidence_digest");

    private final DorisDwsMeituanOrderStatusDailyWriter dorisWriter;
    private final ObjectMapper mapper;

    /**
     * Spring 装配入口。解析器使用独立 {@link ObjectMapper}，与改造前配置类行为一致，
     * 不依赖宿主应用可能被改写的全局 Jackson 配置。
     */
    @Autowired
    public DwsMeituanOrderStatusDailyOutputTypeWriter(DorisDwsMeituanOrderStatusDailyWriter dorisWriter) {
        this(dorisWriter, new ObjectMapper());
    }

    public DwsMeituanOrderStatusDailyOutputTypeWriter(
            DorisDwsMeituanOrderStatusDailyWriter dorisWriter, ObjectMapper mapper) {
        this.dorisWriter = Objects.requireNonNull(dorisWriter, "dorisWriter");
        this.mapper = Objects.requireNonNull(mapper, "mapper");
    }

    @Override
    public ClaimOutputSchema schema() {
        return DwsMeituanOrderStatusDailyRow.SCHEMA;
    }

    /** 零可空列：显式返回空集，与 Schema 的 NOT_NULL 声明一致。 */
    @Override
    public Set<String> nullableColumns() {
        return Set.of();
    }

    @Override
    public CanonicalRow parse(String outputContent, ClaimIdentity claimIdentity) {
        Objects.requireNonNull(claimIdentity, "claimIdentity");
        Map<String, String> values = ClaimOutputContentParser.parseSingleRow(
                mapper, outputContent, DwsMeituanOrderStatusDailyRow.OUTPUT_TYPE,
                BUSINESS_COLUMNS, "DWS_MEITUAN_ORDER_STATUS_DAILY");
        DwsMeituanOrderStatusDailyRow row = new DwsMeituanOrderStatusDailyRow(
                claimIdentity.taskId(),
                claimIdentity.attemptId(),
                claimIdentity.fencingToken(),
                claimIdentity.claimGeneration(),
                values.get("stat_date"),
                values.get("aggregate_rule_version"),
                parseCount(values.get("dwd_row_count"), "dwd_row_count"),
                parseCount(values.get("order_count_total"), "order_count_total"),
                parseCount(values.get("order_count_accepted"), "order_count_accepted"),
                parseCount(values.get("order_count_completed"), "order_count_completed"),
                parseCount(values.get("order_count_cancelled"), "order_count_cancelled"),
                parseCount(values.get("order_count_unverified"), "order_count_unverified"),
                parseCount(values.get("order_count_unknown"), "order_count_unknown"),
                parseCount(values.get("order_count_business_usable"), "order_count_business_usable"),
                parseCount(values.get("order_count_not_business_usable"),
                        "order_count_not_business_usable"),
                values.get("latest_source_event_at"),
                values.get("source_evidence_digest"));
        // 解析即校验：恒等式不成立的行不得进入写入路径。
        row.requireInvariants();
        return row;
    }

    @Override
    public ReadResult read(ClaimIdentity claimIdentity) {
        DorisDwsMeituanOrderStatusDailyWriter.ReadResult existing = dorisWriter.read(
                claimIdentity.taskId(), claimIdentity.attemptId(),
                claimIdentity.fencingToken(), claimIdentity.claimGeneration());
        return existing.present() ? ReadResult.found(existing.row()) : ReadResult.notFound();
    }

    @Override
    public void insert(CanonicalRow row) {
        if (!(row instanceof DwsMeituanOrderStatusDailyRow dwsRow)) {
            throw new IllegalArgumentException("DWS_MEITUAN_ORDER_STATUS_DAILY_ROW_TYPE_MISMATCH");
        }
        dorisWriter.write(dwsRow);
    }

    @Override
    public String physicalLocator(ClaimIdentity claimIdentity) {
        return "doris://data_platform_poc/" + schema().table() + "/"
                + claimIdentity.taskId() + "/" + claimIdentity.attemptId() + "/"
                + claimIdentity.fencingToken() + "/" + claimIdentity.claimGeneration();
    }

    /** 计数列必须是非负整数文本；负值或非数字直接拒绝，不做默认值补齐。 */    private static long parseCount(String value, String column) {
        if (value == null) {
            throw new IllegalArgumentException(
                    "DWS_MEITUAN_ORDER_STATUS_DAILY_COUNT_REQUIRED:" + column);
        }
        final long parsed;
        try {
            parsed = Long.parseLong(value.trim());
        } catch (NumberFormatException exception) {
            throw new IllegalArgumentException(
                    "DWS_MEITUAN_ORDER_STATUS_DAILY_COUNT_INVALID:" + column, exception);
        }
        if (parsed < 0) {
            throw new IllegalArgumentException(
                    "DWS_MEITUAN_ORDER_STATUS_DAILY_COUNT_NEGATIVE:" + column);
        }
        return parsed;
    }
}
