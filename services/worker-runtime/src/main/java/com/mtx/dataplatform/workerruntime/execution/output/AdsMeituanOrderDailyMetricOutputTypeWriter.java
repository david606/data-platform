package com.mtx.dataplatform.workerruntime.execution.output;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.CanonicalRow;
import com.mtx.dataplatform.contracts.ClaimOutputContentParser;
import com.mtx.dataplatform.contracts.ClaimOutputSchema;
import com.mtx.dataplatform.contracts.example.AdsMeituanOrderDailyMetricRow;
import com.mtx.dataplatform.workerruntime.execution.ClaimOutputTypeWriter;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * {@code ADS_MEITUAN_ORDER_DAILY_METRIC_V1} 输出类型的写入实现。
 *
 * <p>与 {@link DwsMeituanOrderStatusDailyOutputTypeWriter} 结构对称，差别只在列集合与
 * 「4 个计数列需要从文本解析为 {@code long}」。</p>
 *
 * <p><b>走严格解析入口 {@code parseSingleRow}</b>：本类型零可空列（没有可用输入时任务失败、
 * 不产出行），不需要可空入口。若误用可空入口，会把「字段缺失」静默变成 NULL，掩盖上游漏字段。</p>
 *
 * <p><b>所有业务列在正文中必须是 JSON 字符串</b>（含 4 个计数列）：
 * {@code ClaimOutputContentParser} 只接受 {@code isTextual()} 的值，非文本值会被判为字段缺失。</p>
 */
@Component
@ConditionalOnProperty(prefix = "platform.doris", name = "enabled", havingValue = "true")
public final class AdsMeituanOrderDailyMetricOutputTypeWriter implements ClaimOutputTypeWriter {

    /** 业务列（不含 Claim 四元组），顺序必须与 {@link AdsMeituanOrderDailyMetricRow} 的规范化字节顺序一致。 */
    private static final List<String> BUSINESS_COLUMNS = List.of(
            "stat_date", "metric_rule_version",
            "order_count_total", "order_count_business_usable",
            "order_count_not_business_usable", "source_dws_row_count",
            "source_dataset_id", "source_aggregate_rule_version",
            "source_dws_evidence_digest");

    private static final String ERROR_PREFIX = "ADS_MEITUAN_ORDER_DAILY_METRIC";

    private final DorisAdsMeituanOrderDailyMetricWriter dorisWriter;
    private final ObjectMapper mapper;

    /**
     * Spring 装配入口。解析器使用独立 {@link ObjectMapper}，与改造前配置类行为一致，
     * 不依赖宿主应用可能被改写的全局 Jackson 配置。
     */
    @Autowired
    public AdsMeituanOrderDailyMetricOutputTypeWriter(DorisAdsMeituanOrderDailyMetricWriter dorisWriter) {
        this(dorisWriter, new ObjectMapper());
    }

    public AdsMeituanOrderDailyMetricOutputTypeWriter(
            DorisAdsMeituanOrderDailyMetricWriter dorisWriter, ObjectMapper mapper) {
        this.dorisWriter = Objects.requireNonNull(dorisWriter, "dorisWriter");
        this.mapper = Objects.requireNonNull(mapper, "mapper");
    }

    @Override
    public ClaimOutputSchema schema() {
        return AdsMeituanOrderDailyMetricRow.SCHEMA;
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
                mapper, outputContent, AdsMeituanOrderDailyMetricRow.OUTPUT_TYPE,
                BUSINESS_COLUMNS, ERROR_PREFIX);
        AdsMeituanOrderDailyMetricRow row = new AdsMeituanOrderDailyMetricRow(
                claimIdentity.taskId(),
                claimIdentity.attemptId(),
                claimIdentity.fencingToken(),
                claimIdentity.claimGeneration(),
                values.get("stat_date"),
                values.get("metric_rule_version"),
                parseCount(values.get("order_count_total"), "order_count_total"),
                parseCount(values.get("order_count_business_usable"), "order_count_business_usable"),
                parseCount(values.get("order_count_not_business_usable"),
                        "order_count_not_business_usable"),
                parseCount(values.get("source_dws_row_count"), "source_dws_row_count"),
                values.get("source_dataset_id"),
                values.get("source_aggregate_rule_version"),
                values.get("source_dws_evidence_digest"));
        // 解析即校验：恒等式不成立的行不得进入写入路径。
        row.requireInvariants();
        return row;
    }

    @Override
    public ReadResult read(ClaimIdentity claimIdentity) {
        DorisAdsMeituanOrderDailyMetricWriter.ReadResult existing = dorisWriter.read(
                claimIdentity.taskId(), claimIdentity.attemptId(),
                claimIdentity.fencingToken(), claimIdentity.claimGeneration());
        return existing.present() ? ReadResult.found(existing.row()) : ReadResult.notFound();
    }

    @Override
    public void insert(CanonicalRow row) {
        if (!(row instanceof AdsMeituanOrderDailyMetricRow adsRow)) {
            throw new IllegalArgumentException("ADS_MEITUAN_ORDER_DAILY_METRIC_ROW_TYPE_MISMATCH");
        }
        dorisWriter.write(adsRow);
    }

    @Override
    public String physicalLocator(ClaimIdentity claimIdentity) {
        return "doris://data_platform_poc/" + schema().table() + "/"
                + claimIdentity.taskId() + "/" + claimIdentity.attemptId() + "/"
                + claimIdentity.fencingToken() + "/" + claimIdentity.claimGeneration();
    }

    /** 计数列必须是非负整数文本；负值或非数字直接拒绝，不做默认值补齐。 */
    private static long parseCount(String value, String column) {
        if (value == null) {
            throw new IllegalArgumentException(ERROR_PREFIX + "_COUNT_REQUIRED:" + column);
        }
        final long parsed;
        try {
            parsed = Long.parseLong(value.trim());
        } catch (NumberFormatException exception) {
            throw new IllegalArgumentException(ERROR_PREFIX + "_COUNT_INVALID:" + column, exception);
        }
        if (parsed < 0) {
            throw new IllegalArgumentException(ERROR_PREFIX + "_COUNT_NEGATIVE:" + column);
        }
        return parsed;
    }
}
