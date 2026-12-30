package com.mtx.dataplatform.workerruntime.execution.output;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.CanonicalRow;
import com.mtx.dataplatform.contracts.ClaimOutputContentParser;
import com.mtx.dataplatform.contracts.ClaimOutputSchema;
import com.mtx.dataplatform.contracts.example.DwdTaobaoShangouOrderItemBatch;
import com.mtx.dataplatform.contracts.example.DwdTaobaoShangouOrderItemRow;
import com.mtx.dataplatform.workerruntime.execution.ClaimOutputTypeWriter;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 商品明细输出类型：一个 Claim 对应一个 {@link DwdTaobaoShangouOrderItemBatch} 和 N 条物理行。
 */
@Component
@ConditionalOnProperty(prefix = "platform.doris", name = "enabled", havingValue = "true")
public final class DwdTaobaoShangouOrderItemOutputTypeWriter implements ClaimOutputTypeWriter {

    private final DorisDwdTaobaoShangouOrderItemWriter dorisWriter;
    private final ObjectMapper mapper;

    @Autowired
    public DwdTaobaoShangouOrderItemOutputTypeWriter(DorisDwdTaobaoShangouOrderItemWriter dorisWriter) {
        this(dorisWriter, new ObjectMapper());
    }

    public DwdTaobaoShangouOrderItemOutputTypeWriter(
            DorisDwdTaobaoShangouOrderItemWriter dorisWriter, ObjectMapper mapper) {
        this.dorisWriter = Objects.requireNonNull(dorisWriter, "dorisWriter");
        this.mapper = Objects.requireNonNull(mapper, "mapper");
    }

    @Override
    public ClaimOutputSchema schema() {
        return DwdTaobaoShangouOrderItemRow.SCHEMA;
    }

    @Override
    public Set<String> nullableColumns() {
        return DwdTaobaoShangouOrderItemRow.NULLABLE_COLUMNS;
    }

    @Override
    public CanonicalRow parse(String outputContent, ClaimIdentity claimIdentity) {
        List<Map<String, String>> parsed = ClaimOutputContentParser.parseRowsWithNullables(
                mapper, outputContent, DwdTaobaoShangouOrderItemRow.OUTPUT_TYPE,
                DwdTaobaoShangouOrderItemRow.BUSINESS_COLUMNS, nullableColumns(),
                "DWD_TAOBAO_SHANGOU_ORDER_ITEM");
        List<DwdTaobaoShangouOrderItemRow> rows = new ArrayList<>(parsed.size());
        for (Map<String, String> values : parsed) {
            rows.add(new DwdTaobaoShangouOrderItemRow(
                    claimIdentity.taskId(), claimIdentity.attemptId(),
                    claimIdentity.fencingToken(), claimIdentity.claimGeneration(),
                    values.get("item_line_key"), values.get("order_id"),
                    Integer.parseInt(values.get("item_seq")), values.get("parent_item_line_key"),
                    values.get("item_type"), values.get("item_type_rule"), values.get("item_type_evidence"),
                    values.get("platform_item_id_raw"), values.get("platform_sku_id_raw"),
                    values.get("unique_id_raw"), values.get("raw_food_type"), values.get("raw_group_type"),
                    values.get("quantity"), values.get("unit_price"),
                    values.get("line_amount"), values.get("user_pay_amount"),
                    parseBoolean(values.get("owns_order_amount")),
                    values.get("amount_unit"), values.get("amount_semantics"),
                    values.get("amount_evidence"), values.get("join_rule"),
                    values.get("source_header_dataset_version_id"), values.get("source_header_task_id"),
                    values.get("source_header_attempt_id"), values.get("source_header_fencing_token"),
                    values.get("source_header_claim_generation"), values.get("source_header_content_digest"),
                    values.get("source_detail_dataset_version_id"), values.get("source_detail_task_id"),
                    values.get("source_detail_attempt_id"), values.get("source_detail_fencing_token"),
                    values.get("source_detail_claim_generation"), values.get("source_detail_content_digest")));
        }
        return new DwdTaobaoShangouOrderItemBatch(rows);
    }

    @Override
    public ReadResult read(ClaimIdentity claimIdentity) {
        DorisDwdTaobaoShangouOrderItemWriter.ReadResult existing = dorisWriter.read(
                claimIdentity.taskId(), claimIdentity.attemptId(),
                claimIdentity.fencingToken(), claimIdentity.claimGeneration());
        return existing.present() ? ReadResult.found(existing.batch()) : ReadResult.notFound();
    }

    @Override
    public long rowCount(CanonicalRow row) {
        if (!(row instanceof DwdTaobaoShangouOrderItemBatch batch)) {
            throw new IllegalArgumentException("DWD_TAOBAO_SHANGOU_ORDER_ITEM_ROW_TYPE_MISMATCH");
        }
        return batch.rowCount();
    }

    @Override
    public void insert(CanonicalRow row) {
        if (!(row instanceof DwdTaobaoShangouOrderItemBatch batch)) {
            throw new IllegalArgumentException("DWD_TAOBAO_SHANGOU_ORDER_ITEM_ROW_TYPE_MISMATCH");
        }
        dorisWriter.write(batch);
    }

    @Override
    public boolean resumeIncompleteClaimWrite() {
        return true;
    }

    @Override
    public String physicalLocator(ClaimIdentity claimIdentity) {
        return "doris://data_platform_poc/" + schema().table() + "/"
                + claimIdentity.taskId() + "/" + claimIdentity.attemptId() + "/"
                + claimIdentity.fencingToken() + "/" + claimIdentity.claimGeneration();
    }

    private static boolean parseBoolean(String value) {
        if ("true".equalsIgnoreCase(value)) {
            return true;
        }
        if ("false".equalsIgnoreCase(value)) {
            return false;
        }
        throw new IllegalArgumentException("DWD_TAOBAO_SHANGOU_ORDER_ITEM_BOOLEAN_INVALID:owns_order_amount");
    }
}
