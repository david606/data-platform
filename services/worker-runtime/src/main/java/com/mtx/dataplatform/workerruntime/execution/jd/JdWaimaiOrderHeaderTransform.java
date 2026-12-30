package com.mtx.dataplatform.workerruntime.execution.jd;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.example.DwdJdWaimaiOrderHeaderRow;
import com.mtx.dataplatform.contracts.example.OdsJdNewOrderRow;
import com.mtx.dataplatform.contracts.example.OdsJdOrderDetailQueryRow;
import com.mtx.dataplatform.workerruntime.execution.executor.WorkerExecutionResult;
import com.mtx.dataplatform.workerruntime.execution.transform.DataTransformHandler;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * 京东外卖订单头 DWD：已发布 newOrder + order/es/query → {@code DWD_JD_WAIMAI_ORDER_HEADER_V1}。
 */
@Component
public final class JdWaimaiOrderHeaderTransform implements DataTransformHandler {

    private static final String FAILURE_CATEGORY = "TRANSFORM_VALIDATION";

    private final ObjectMapper mapper;
    private final PublishedJdWaimaiOdsLookup jdLookup;

    public JdWaimaiOrderHeaderTransform(ObjectMapper mapper, PublishedJdWaimaiOdsLookup jdLookup) {
        this.mapper = Objects.requireNonNull(mapper, "mapper");
        this.jdLookup = Objects.requireNonNull(jdLookup, "jdLookup");
    }

    @Override
    public String transformId() {
        return DwdJdWaimaiOrderHeaderRow.TRANSFORM_ID;
    }

    @Override
    public WorkerExecutionResult transform(String orderId) {
        final PublishedJdWaimaiOdsLookup.PublishedRow<OdsJdNewOrderRow> anchor;
        try {
            anchor = jdLookup.requirePublishedNewOrder(orderId);
        } catch (PublishedJdWaimaiOdsLookup.LookupException exception) {
            return invalid(safeCode(exception.getMessage()));
        }
        final PublishedJdWaimaiOdsLookup.PublishedRow<OdsJdOrderDetailQueryRow> detail;
        try {
            detail = jdLookup.requirePublishedDetail(orderId);
        } catch (PublishedJdWaimaiOdsLookup.LookupException exception) {
            return invalid(safeCode(exception.getMessage()));
        }
        OdsJdNewOrderRow anchorRow = anchor.row();
        OdsJdOrderDetailQueryRow detailRow = detail.row();
        if (!orderId.equals(anchorRow.billId()) || !orderId.equals(detailRow.orderId())) {
            return invalid("JD_DWD_BILL_ID_ORDER_ID_MISMATCH");
        }
        if (!"200".equals(detailRow.queryHttpStatus())) {
            return invalid("JD_DWD_ORDER_DETAIL_HTTP_INVALID");
        }
        final JsonNode body;
        try {
            body = mapper.reader()
                    .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                    .readTree(detailRow.queryResponseJson());
        } catch (IOException exception) {
            return invalid("JD_DWD_ORDER_DETAIL_JSON_INVALID");
        }
        if (body == null || !body.isObject()) {
            return invalid("JD_DWD_ORDER_DETAIL_JSON_INVALID");
        }
        JsonNode payload = body.path("data").isObject() ? body.get("data") : body;
        JsonNode idNode = payload.get("orderId");
        if (idNode == null || idNode.isNull() || !idNode.isValueNode()
                || !orderId.equals(idNode.asText().trim())) {
            return invalid("JD_DWD_BILL_ID_ORDER_ID_MISMATCH");
        }
        String rawStatus = text(payload, "orderStatus");
        if (rawStatus == null) {
            return invalid("JD_DWD_ORDER_STATUS_MISSING");
        }
        Long totalPriceCent = integerAmount(payload.get("orderTotalMoney"));
        if (totalPriceCent == null || totalPriceCent < 0) {
            return invalid("JD_DWD_TOTAL_PRICE_MISSING");
        }
        JdHeaderRow row = new JdHeaderRow(
                orderId,
                anchorRow.appKey(),
                rawStatus,
                DwdJdWaimaiOrderHeaderRow.STATUS_MAPPING_RULE,
                DwdJdWaimaiOrderHeaderRow.STATUS_MAPPING_EVIDENCE,
                Long.toString(totalPriceCent),
                DwdJdWaimaiOrderHeaderRow.AMOUNT_UNIT,
                DwdJdWaimaiOrderHeaderRow.AMOUNT_SEMANTICS,
                DwdJdWaimaiOrderHeaderRow.AMOUNT_EVIDENCE,
                DwdJdWaimaiOrderHeaderRow.JOIN_RULE,
                anchor.datasetVersionId(),
                anchorRow.taskId(),
                anchorRow.attemptId(),
                Long.toString(anchorRow.fencingToken()),
                Long.toString(anchorRow.claimGeneration()),
                anchorRow.contentDigest(),
                detail.datasetVersionId(),
                detailRow.taskId(),
                detailRow.attemptId(),
                Long.toString(detailRow.fencingToken()),
                Long.toString(detailRow.claimGeneration()),
                detailRow.contentDigest());
        try {
            return WorkerExecutionResult.succeeded(mapper.writeValueAsString(
                    new OutputEnvelope(DwdJdWaimaiOrderHeaderRow.OUTPUT_TYPE, List.of(row))));
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("DATA_TRANSFORM_OUTPUT_SERIALIZATION_FAILED", exception);
        }
    }

    private static String text(JsonNode document, String field) {
        JsonNode node = document.get(field);
        if (node == null || node.isNull() || !node.isValueNode()) {
            return null;
        }
        String value = node.asText().trim();
        return value.isBlank() ? null : value;
    }

    private static Long integerAmount(JsonNode node) {
        if (node == null || node.isNull()) {
            return null;
        }
        if (node.isIntegralNumber()) {
            return node.asLong();
        }
        if (!node.isValueNode()) {
            return null;
        }
        String text = node.asText().trim();
        if (text.isBlank() || text.contains(".") || text.contains("e") || text.contains("E")) {
            return null;
        }
        try {
            return Long.parseLong(text);
        } catch (NumberFormatException exception) {
            return null;
        }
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

    private record JdHeaderRow(
            String order_id,
            String source_app_key,
            String raw_order_status,
            String status_mapping_rule,
            String status_mapping_evidence,
            String total_price_cent,
            String amount_unit,
            String amount_semantics,
            String amount_evidence,
            String join_rule,
            String source_new_order_dataset_version_id,
            String source_new_order_task_id,
            String source_new_order_attempt_id,
            String source_new_order_fencing_token,
            String source_new_order_claim_generation,
            String source_new_order_content_digest,
            String source_detail_dataset_version_id,
            String source_detail_task_id,
            String source_detail_attempt_id,
            String source_detail_fencing_token,
            String source_detail_claim_generation,
            String source_detail_content_digest
    ) {
    }
}
