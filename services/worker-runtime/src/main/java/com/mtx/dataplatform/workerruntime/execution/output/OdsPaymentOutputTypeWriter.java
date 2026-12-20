package com.mtx.dataplatform.workerruntime.execution.output;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.CanonicalRow;
import com.mtx.dataplatform.contracts.ClaimOutputContentParser;
import com.mtx.dataplatform.contracts.ClaimOutputSchema;
import com.mtx.dataplatform.contracts.poc.OdsPaymentPocRow;
import com.mtx.dataplatform.workerruntime.execution.ClaimOutputTypeWriter;

import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * {@code ODS_PAYMENT_OBSERVATION_POC_V1} 输出类型的写入实现。
 *
 * <p>这是「新增一个 Writer」的完整示例：实现 {@link ClaimOutputTypeWriter} 并注册为 Bean，
 * 即可被 {@link WorkerOutputTypeRegistry} 自动发现。适配器、Manifest 写入和读回确认
 * 全部复用平台既有逻辑，本类只负责「正文 → 业务行」和「业务行 → 物理端口」的翻译。</p>
 */
public final class OdsPaymentOutputTypeWriter implements ClaimOutputTypeWriter {

    /** 业务列（不含 Claim 四元组），顺序必须与 {@link OdsPaymentPocRow} 的规范化字节顺序一致。 */
    private static final List<String> BUSINESS_COLUMNS = List.of(
            "order_id", "pay_type", "amount", "currency",
            "input_ref", "input_version", "input_content_type", "raw_payload_sha256");

    private final DorisOdsPaymentWriter dorisWriter;
    private final ObjectMapper mapper;

    public OdsPaymentOutputTypeWriter(DorisOdsPaymentWriter dorisWriter, ObjectMapper mapper) {
        this.dorisWriter = Objects.requireNonNull(dorisWriter, "dorisWriter");
        this.mapper = Objects.requireNonNull(mapper, "mapper");
    }

    @Override
    public ClaimOutputSchema schema() {
        return OdsPaymentPocRow.SCHEMA;
    }

    @Override
    public CanonicalRow parse(String outputContent, ClaimIdentity claimIdentity) {
        Objects.requireNonNull(claimIdentity, "claimIdentity");
        Map<String, String> values = ClaimOutputContentParser.parseSingleRow(
                mapper, outputContent, OdsPaymentPocRow.OUTPUT_TYPE, BUSINESS_COLUMNS, "ODS_PAYMENT");
        return new OdsPaymentPocRow(
                claimIdentity.taskId(),
                claimIdentity.attemptId(),
                claimIdentity.fencingToken(),
                claimIdentity.claimGeneration(),
                values.get("order_id"),
                values.get("pay_type"),
                values.get("amount"),
                values.get("currency"),
                values.get("input_ref"),
                values.get("input_version"),
                values.get("input_content_type"),
                values.get("raw_payload_sha256"));
    }

    @Override
    public ReadResult read(ClaimIdentity claimIdentity) {
        DorisOdsPaymentWriter.ReadResult existing = dorisWriter.read(
                claimIdentity.taskId(), claimIdentity.attemptId(),
                claimIdentity.fencingToken(), claimIdentity.claimGeneration());
        return existing.present() ? ReadResult.found(existing.row()) : ReadResult.notFound();
    }

    @Override
    public void insert(CanonicalRow row) {
        if (!(row instanceof OdsPaymentPocRow paymentRow)) {
            throw new IllegalArgumentException("ODS_PAYMENT_ROW_TYPE_MISMATCH");
        }
        dorisWriter.write(paymentRow);
    }

    @Override
    public String physicalLocator(ClaimIdentity claimIdentity) {
        return "doris://data_platform_poc/" + schema().table() + "/"
                + claimIdentity.taskId() + "/" + claimIdentity.attemptId() + "/"
                + claimIdentity.fencingToken() + "/" + claimIdentity.claimGeneration();
    }
}
