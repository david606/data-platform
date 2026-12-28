package com.mtx.dataplatform.workerruntime.execution.output;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.CanonicalRow;
import com.mtx.dataplatform.contracts.ClaimOutputContentParser;
import com.mtx.dataplatform.contracts.ClaimOutputSchema;
import com.mtx.dataplatform.contracts.example.DimMeituanOrderStatusRow;
import com.mtx.dataplatform.workerruntime.execution.ClaimOutputTypeWriter;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * {@code DIM_MEITUAN_ORDER_STATUS_V1} 输出类型的写入实现。
 *
 * <p>与 {@link DwdMeituanOrderOutputTypeWriter} 结构对称：解析正文、精确写入并按 Claim 身份读回确认。
 * 差异在于本类型<b>没有可空列</b>，因此走严格解析入口 {@code parseSingleRow}，
 * 每个业务列都必须存在、是文本且非空白。</p>
 */
@Component
@ConditionalOnProperty(prefix = "platform.doris", name = "enabled", havingValue = "true")
public final class DimMeituanOrderStatusOutputTypeWriter implements ClaimOutputTypeWriter {

    /** 业务列（不含 Claim 四元组），顺序必须与 {@link DimMeituanOrderStatusRow} 的规范化字节顺序一致。 */
    private static final List<String> BUSINESS_COLUMNS = List.of(
            "raw_status", "order_status", "status_mapping_evidence", "status_description",
            "business_usable", "spec_reference", "mapping_rule_version",
            "source_task_id", "source_attempt_id", "source_raw_payload_sha256");

    private final DorisDimMeituanOrderStatusWriter dorisWriter;
    private final ObjectMapper mapper;

    /**
     * Spring 装配入口。解析器使用独立 {@link ObjectMapper}，与改造前配置类行为一致，
     * 不依赖宿主应用可能被改写的全局 Jackson 配置。
     */
    @Autowired
    public DimMeituanOrderStatusOutputTypeWriter(DorisDimMeituanOrderStatusWriter dorisWriter) {
        this(dorisWriter, new ObjectMapper());
    }

    public DimMeituanOrderStatusOutputTypeWriter(
            DorisDimMeituanOrderStatusWriter dorisWriter, ObjectMapper mapper) {
        this.dorisWriter = Objects.requireNonNull(dorisWriter, "dorisWriter");
        this.mapper = Objects.requireNonNull(mapper, "mapper");
    }

    @Override
    public ClaimOutputSchema schema() {
        return DimMeituanOrderStatusRow.SCHEMA;
    }

    /** 本类型没有可空列，因此沿用接口默认的空集，走严格解析入口。 */
    @Override
    public Set<String> nullableColumns() {
        return Set.of();
    }

    @Override
    public CanonicalRow parse(String outputContent, ClaimIdentity claimIdentity) {
        Objects.requireNonNull(claimIdentity, "claimIdentity");
        Map<String, String> values = ClaimOutputContentParser.parseSingleRow(
                mapper, outputContent, DimMeituanOrderStatusRow.OUTPUT_TYPE,
                BUSINESS_COLUMNS, "DIM_MEITUAN_ORDER_STATUS");
        return new DimMeituanOrderStatusRow(
                claimIdentity.taskId(),
                claimIdentity.attemptId(),
                claimIdentity.fencingToken(),
                claimIdentity.claimGeneration(),
                values.get("raw_status"),
                values.get("order_status"),
                values.get("status_mapping_evidence"),
                values.get("status_description"),
                parseBoolean(values.get("business_usable")),
                values.get("spec_reference"),
                values.get("mapping_rule_version"),
                values.get("source_task_id"),
                values.get("source_attempt_id"),
                values.get("source_raw_payload_sha256"));
    }

    @Override
    public ReadResult read(ClaimIdentity claimIdentity) {
        DorisDimMeituanOrderStatusWriter.ReadResult existing = dorisWriter.read(
                claimIdentity.taskId(), claimIdentity.attemptId(),
                claimIdentity.fencingToken(), claimIdentity.claimGeneration());
        return existing.present() ? ReadResult.found(existing.row()) : ReadResult.notFound();
    }

    @Override
    public void insert(CanonicalRow row) {
        if (!(row instanceof DimMeituanOrderStatusRow dimRow)) {
            throw new IllegalArgumentException("DIM_MEITUAN_ORDER_STATUS_ROW_TYPE_MISMATCH");
        }
        dorisWriter.write(dimRow);
    }

    @Override
    public String physicalLocator(ClaimIdentity claimIdentity) {
        return "doris://data_platform_poc/" + schema().table() + "/"
                + claimIdentity.taskId() + "/" + claimIdentity.attemptId() + "/"
                + claimIdentity.fencingToken() + "/" + claimIdentity.claimGeneration();
    }

    /** 只接受 {@code "true"} / {@code "false"}：其他写法（如 1/0）会掩盖输出契约漂移。 */
    private static boolean parseBoolean(String value) {
        if ("true".equalsIgnoreCase(value)) {
            return true;
        }
        if ("false".equalsIgnoreCase(value)) {
            return false;
        }
        throw new IllegalArgumentException("DIM_MEITUAN_ORDER_STATUS_BOOLEAN_INVALID:business_usable");
    }
}
