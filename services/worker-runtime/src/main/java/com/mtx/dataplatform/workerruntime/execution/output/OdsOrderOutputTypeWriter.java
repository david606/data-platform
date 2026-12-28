package com.mtx.dataplatform.workerruntime.execution.output;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.CanonicalRow;
import com.mtx.dataplatform.contracts.ClaimOutputContentParser;
import com.mtx.dataplatform.contracts.ClaimOutputSchema;
import com.mtx.dataplatform.contracts.poc.OdsOrderPocRow;
import com.mtx.dataplatform.workerruntime.execution.ClaimOutputTypeWriter;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * {@code ODS_ORDER_POC_V1} 输出类型的写入实现。
 *
 * <p>本类只承担「输出类型 → 业务行 → 物理写入端口」的翻译职责：解析严格沿用共享
 * {@link ClaimOutputContentParser}，物理读写全部委托给既有的 {@link DorisOdsOrderWriter}。
 * 这样既保持旧 ODS Order 链路的 SQL、列顺序、摘要口径完全不变，又让它和其它新输出类型
 * 一样通过 {@link WorkerOutputTypeRegistry} 注册与分派。</p>
 *
 * <p>错误码口径：解析失败沿用 {@code ODS_ORDER_} 前缀，与改造前的错误码保持一致，
 * 便于既有排障手册与日志检索继续有效。</p>
 */
@Component
@ConditionalOnProperty(prefix = "platform.doris", name = "enabled", havingValue = "true")
public final class OdsOrderOutputTypeWriter implements ClaimOutputTypeWriter {

    /** 业务列（不含 Claim 四元组），顺序必须与 {@link OdsOrderPocRow} 的规范化字节顺序一致。 */
    private static final List<String> BUSINESS_COLUMNS = List.of(
            "order_id", "input_ref", "input_version", "input_content_type", "raw_payload_sha256");

    private final DorisOdsOrderWriter dorisWriter;
    private final ObjectMapper mapper;

    /**
     * Spring 装配入口。解析器使用独立 {@link ObjectMapper}，与改造前配置类行为一致，
     * 不依赖宿主应用可能被改写的全局 Jackson 配置。
     */
    @Autowired
    public OdsOrderOutputTypeWriter(DorisOdsOrderWriter dorisWriter) {
        this(dorisWriter, new ObjectMapper());
    }

    public OdsOrderOutputTypeWriter(DorisOdsOrderWriter dorisWriter, ObjectMapper mapper) {
        this.dorisWriter = Objects.requireNonNull(dorisWriter, "dorisWriter");
        this.mapper = Objects.requireNonNull(mapper, "mapper");
    }

    @Override
    public ClaimOutputSchema schema() {
        return OdsOrderPocRow.SCHEMA;
    }

    @Override
    public CanonicalRow parse(String outputContent, ClaimIdentity claimIdentity) {
        Objects.requireNonNull(claimIdentity, "claimIdentity");
        Map<String, String> values = ClaimOutputContentParser.parseSingleRow(
                mapper, outputContent, OdsOrderPocRow.OUTPUT_TYPE, BUSINESS_COLUMNS, "ODS_ORDER");
        return new OdsOrderPocRow(
                claimIdentity.taskId(),
                claimIdentity.attemptId(),
                claimIdentity.fencingToken(),
                claimIdentity.claimGeneration(),
                values.get("order_id"),
                values.get("input_ref"),
                values.get("input_version"),
                values.get("input_content_type"),
                values.get("raw_payload_sha256"));
    }

    @Override
    public ReadResult read(ClaimIdentity claimIdentity) {
        DorisOdsOrderWriter.ReadResult existing = dorisWriter.read(
                claimIdentity.taskId(), claimIdentity.attemptId(),
                claimIdentity.fencingToken(), claimIdentity.claimGeneration());
        return existing.present() ? ReadResult.found(existing.row()) : ReadResult.notFound();
    }

    @Override
    public void insert(CanonicalRow row) {
        dorisWriter.write(requireOdsRow(row));
    }

    /** 物理定位符：{@code doris://<database>/<table>/<claim identity>}。 */
    @Override
    public String physicalLocator(ClaimIdentity claimIdentity) {
        return "doris://data_platform_poc/" + schema().table() + "/"
                + claimIdentity.taskId() + "/" + claimIdentity.attemptId() + "/"
                + claimIdentity.fencingToken() + "/" + claimIdentity.claimGeneration();
    }

    private static OdsOrderPocRow requireOdsRow(CanonicalRow row) {
        if (row instanceof OdsOrderPocRow odsRow) {
            return odsRow;
        }
        throw new IllegalArgumentException("ODS_ORDER_ROW_TYPE_MISMATCH");
    }
}
