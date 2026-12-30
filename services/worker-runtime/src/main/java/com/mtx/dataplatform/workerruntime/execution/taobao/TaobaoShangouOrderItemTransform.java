package com.mtx.dataplatform.workerruntime.execution.taobao;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.example.DwdTaobaoShangouOrderHeaderRow;
import com.mtx.dataplatform.contracts.example.DwdTaobaoShangouOrderItemRow;
import com.mtx.dataplatform.contracts.example.OdsTaobaoOrderDetailQueryRow;
import com.mtx.dataplatform.workerruntime.execution.executor.WorkerExecutionResult;
import com.mtx.dataplatform.workerruntime.execution.transform.DataTransformHandler;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * 淘宝闪购订单商品明细 DWD：已发布订单头 + getOrder → 多行明细。
 */
@Component
public final class TaobaoShangouOrderItemTransform implements DataTransformHandler {

    private static final String FAILURE_CATEGORY = "TRANSFORM_VALIDATION";

    private final ObjectMapper mapper;
    private final PublishedTaobaoShangouOdsLookup lookup;

    public TaobaoShangouOrderItemTransform(ObjectMapper mapper, PublishedTaobaoShangouOdsLookup lookup) {
        this.mapper = Objects.requireNonNull(mapper, "mapper");
        this.lookup = Objects.requireNonNull(lookup, "lookup");
    }

    @Override
    public String transformId() {
        return DwdTaobaoShangouOrderItemRow.TRANSFORM_ID;
    }

    @Override
    public WorkerExecutionResult transform(String orderId) {
        final PublishedTaobaoShangouOdsLookup.PublishedRow<DwdTaobaoShangouOrderHeaderRow> header;
        try {
            header = lookup.requirePublishedHeader(orderId);
        } catch (PublishedTaobaoShangouOdsLookup.LookupException exception) {
            return invalid(safeCode(exception.getMessage()));
        }
        final PublishedTaobaoShangouOdsLookup.PublishedRow<OdsTaobaoOrderDetailQueryRow> detail;
        try {
            detail = lookup.requirePublishedGetOrder(orderId);
        } catch (PublishedTaobaoShangouOdsLookup.LookupException exception) {
            return invalid(safeCode(exception.getMessage()));
        }
        DwdTaobaoShangouOrderHeaderRow headerRow = header.row();
        OdsTaobaoOrderDetailQueryRow detailRow = detail.row();
        if (!orderId.equals(headerRow.orderId()) || !orderId.equals(detailRow.orderId())) {
            return invalid("TAOBAO_DWD_ITEMS_ORDER_ID_MISMATCH");
        }
        if (!"200".equals(detailRow.queryHttpStatus())) {
            return invalid("TAOBAO_DWD_ORDER_DETAIL_HTTP_INVALID");
        }
        final JsonNode body;
        try {
            body = mapper.reader()
                    .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                    .readTree(detailRow.queryResponseJson());
        } catch (IOException exception) {
            return invalid("TAOBAO_DWD_ORDER_DETAIL_JSON_INVALID");
        }
        final List<DwdTaobaoShangouOrderItemRow> rows;
        try {
            rows = TaobaoShangouOrderItemTransformer.expand(
                    orderId, body, headerRow, header.datasetVersionId(),
                    detail.datasetVersionId(), detailRow.taskId(), detailRow.attemptId(),
                    detailRow.fencingToken(), detailRow.claimGeneration(), detailRow.contentDigest(),
                    "pending-task", "pending-attempt", 1L, 1L);
        } catch (TaobaoShangouOrderItemTransformer.TransformException exception) {
            return invalid(safeCode(exception.getMessage()));
        }
        try {
            return WorkerExecutionResult.succeeded(mapper.writeValueAsString(
                    new OutputEnvelope(DwdTaobaoShangouOrderItemRow.OUTPUT_TYPE, rows.stream()
                            .map(TaobaoShangouOrderItemTransform::toItemOutput)
                            .toList())));
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("DATA_TRANSFORM_OUTPUT_SERIALIZATION_FAILED", exception);
        }
    }

    private static ItemOutputRow toItemOutput(DwdTaobaoShangouOrderItemRow row) {
        return new ItemOutputRow(
                row.itemLineKey(), row.orderId(), Integer.toString(row.itemSeq()), row.parentItemLineKey(),
                row.itemType(), row.itemTypeRule(), row.itemTypeEvidence(),
                row.platformItemIdRaw(), row.platformSkuIdRaw(), row.uniqueIdRaw(),
                row.rawFoodType(), row.rawGroupType(),
                row.quantity(), row.unitPrice(), row.lineAmount(), row.userPayAmount(),
                Boolean.toString(row.ownsOrderAmount()),
                row.amountUnit(), row.amountSemantics(), row.amountEvidence(), row.joinRule(),
                row.sourceHeaderDatasetVersionId(), row.sourceHeaderTaskId(), row.sourceHeaderAttemptId(),
                row.sourceHeaderFencingToken(), row.sourceHeaderClaimGeneration(), row.sourceHeaderContentDigest(),
                row.sourceDetailDatasetVersionId(), row.sourceDetailTaskId(), row.sourceDetailAttemptId(),
                row.sourceDetailFencingToken(), row.sourceDetailClaimGeneration(), row.sourceDetailContentDigest());
    }

    private static String safeCode(String rawCode) {
        if (rawCode == null || rawCode.isBlank()) {
            return "DATA_TRANSFORM_FAILED";
        }
        return rawCode.replace(':', '_').replaceAll("[^A-Za-z0-9_.-]", "_").toUpperCase(Locale.ROOT);
    }

    private static WorkerExecutionResult invalid(String errorCode) {
        return WorkerExecutionResult.failed(FAILURE_CATEGORY, errorCode);
    }

    private record OutputEnvelope(String output_type, List<?> rows) {
    }

    private record ItemOutputRow(
            String item_line_key,
            String order_id,
            String item_seq,
            String parent_item_line_key,
            String item_type,
            String item_type_rule,
            String item_type_evidence,
            String platform_item_id_raw,
            String platform_sku_id_raw,
            String unique_id_raw,
            String raw_food_type,
            String raw_group_type,
            String quantity,
            String unit_price,
            String line_amount,
            String user_pay_amount,
            String owns_order_amount,
            String amount_unit,
            String amount_semantics,
            String amount_evidence,
            String join_rule,
            String source_header_dataset_version_id,
            String source_header_task_id,
            String source_header_attempt_id,
            String source_header_fencing_token,
            String source_header_claim_generation,
            String source_header_content_digest,
            String source_detail_dataset_version_id,
            String source_detail_task_id,
            String source_detail_attempt_id,
            String source_detail_fencing_token,
            String source_detail_claim_generation,
            String source_detail_content_digest
    ) {
    }
}
