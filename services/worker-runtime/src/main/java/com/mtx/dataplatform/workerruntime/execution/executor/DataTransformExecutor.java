package com.mtx.dataplatform.workerruntime.execution.executor;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.example.DwdFuiouCandidateOrderHeaderRow;
import com.mtx.dataplatform.contracts.example.DwdJdWaimaiOrderHeaderRow;
import com.mtx.dataplatform.contracts.example.DwdTaobaoShangouOrderHeaderRow;
import com.mtx.dataplatform.contracts.example.DwdTaobaoShangouOrderItemRow;
import com.mtx.dataplatform.contracts.example.OdsFuiouOrderPushRow;
import com.mtx.dataplatform.contracts.example.OdsJdNewOrderRow;
import com.mtx.dataplatform.contracts.example.OdsJdOrderDetailQueryRow;
import com.mtx.dataplatform.contracts.example.OdsTaobaoOrderDetailQueryRow;
import com.mtx.dataplatform.contracts.example.OdsTaobaoShangouOrderRow;
import com.mtx.dataplatform.contracts.transform.DataTransformReference;
import com.mtx.dataplatform.workerruntime.execution.fuiou.PublishedFuiouOrderLookup;
import com.mtx.dataplatform.workerruntime.execution.jd.PublishedJdWaimaiOdsLookup;
import com.mtx.dataplatform.workerruntime.execution.taobao.PublishedTaobaoShangouOdsLookup;
import com.mtx.dataplatform.workerruntime.execution.taobao.TaobaoShangouOrderItemTransformer;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.util.List;
import java.util.Locale;

/**
 * 通用 {@code DATA_TRANSFORM}。通过命令 JSON 的 {@code transformId} 选择白名单转换。
 *
 * <p>当前白名单：淘宝订单头/商品明细、京东订单头、富友候选订单头。
 * 不走 {@code ods-row://} 未发布行。</p>
 */
@Component
@ConditionalOnBean({PublishedTaobaoShangouOdsLookup.class, PublishedJdWaimaiOdsLookup.class})
@ConditionalOnProperty(
        prefix = "worker-runtime.executor.data-transform",
        name = "enabled",
        havingValue = "true",
        matchIfMissing = true)
public class DataTransformExecutor implements WorkerExecutor {

    public static final String TASK_TYPE = "DATA_TRANSFORM";

    private static final String FAILURE_CATEGORY = "TRANSFORM_VALIDATION";

    private final ObjectMapper mapper;
    private final PublishedTaobaoShangouOdsLookup lookup;
    private final PublishedJdWaimaiOdsLookup jdLookup;
    private final PublishedFuiouOrderLookup fuiouLookup;

    public DataTransformExecutor(ObjectMapper mapper, PublishedTaobaoShangouOdsLookup lookup) {
        this(mapper, lookup, null, null);
    }

    public DataTransformExecutor(ObjectMapper mapper, PublishedTaobaoShangouOdsLookup lookup,
            PublishedJdWaimaiOdsLookup jdLookup) {
        this(mapper, lookup, jdLookup, null);
    }

    @org.springframework.beans.factory.annotation.Autowired
    public DataTransformExecutor(ObjectMapper mapper, PublishedTaobaoShangouOdsLookup lookup,
            PublishedJdWaimaiOdsLookup jdLookup, PublishedFuiouOrderLookup fuiouLookup) {
        this.mapper = mapper;
        this.lookup = lookup;
        this.jdLookup = jdLookup;
        this.fuiouLookup = fuiouLookup;
    }

    @Override
    public String taskType() {
        return TASK_TYPE;
    }

    @Override
    public WorkerExecutionResult execute(WorkerExecutionContext context) {
        if (context == null || context.snapshot() == null) {
            throw new IllegalArgumentException("EXECUTION_SNAPSHOT_REQUIRED");
        }
        if (!TASK_TYPE.equals(context.snapshot().taskType())) {
            throw new IllegalArgumentException("DATA_TRANSFORM_EXECUTOR_TASK_TYPE_MISMATCH");
        }
        if (context.inputs().size() != 1) {
            return invalid("DATA_TRANSFORM_INPUT_REFERENCE_COUNT_INVALID");
        }
        ResolvedExecutionInput input = context.inputs().get(0);
        if (!isJsonContentType(input.contentType())) {
            return invalid("DATA_TRANSFORM_INPUT_UNSUPPORTED_CONTENT_TYPE");
        }
        final JsonNode command;
        try {
            command = mapper.reader()
                    .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                    .readTree(input.content());
        } catch (IOException exception) {
            return invalid("DATA_TRANSFORM_INPUT_INVALID_JSON");
        }
        if (command == null || !command.isObject()) {
            return invalid("DATA_TRANSFORM_INPUT_INVALID");
        }
        String transformId = text(command, "transformId");
        String orderId = text(command, "orderId");
        if (transformId == null || orderId == null) {
            return invalid("DATA_TRANSFORM_COMMAND_INVALID");
        }
        String expected = DataTransformReference.canonicalCommandJson(transformId, orderId);
        if (!expected.equals(new String(input.content(), java.nio.charset.StandardCharsets.UTF_8))) {
            return invalid("DATA_TRANSFORM_COMMAND_CANONICAL_MISMATCH");
        }
        if (DwdTaobaoShangouOrderHeaderRow.TRANSFORM_ID.equals(transformId)) {
            return transformTaobaoOrderHeader(orderId);
        }
        if (DwdTaobaoShangouOrderItemRow.TRANSFORM_ID.equals(transformId)) {
            return transformTaobaoOrderItems(orderId);
        }
        if (DwdJdWaimaiOrderHeaderRow.TRANSFORM_ID.equals(transformId)) {
            return transformJdOrderHeader(orderId);
        }
        if (DwdFuiouCandidateOrderHeaderRow.TRANSFORM_ID.equals(transformId)) {
            return transformFuiouCandidateOrderHeader(orderId);
        }
        return invalid("DATA_TRANSFORM_UNKNOWN");
    }

    private WorkerExecutionResult transformFuiouCandidateOrderHeader(String orderNo) {
        if (fuiouLookup == null) {
            return invalid("DATA_TRANSFORM_UNKNOWN");
        }
        final PublishedFuiouOrderLookup.PublishedRow<OdsFuiouOrderPushRow> published;
        try {
            published = fuiouLookup.requirePublishedOrder(orderNo);
        } catch (PublishedFuiouOrderLookup.LookupException exception) {
            return invalid(safeCode(exception.getMessage()));
        }
        OdsFuiouOrderPushRow ods = published.row();
        if (!orderNo.equals(ods.orderNo())) {
            return invalid("FUIOU_DWD_ORDER_NO_MISMATCH");
        }
        String orderType = ods.orderType();
        if (DwdFuiouCandidateOrderHeaderRow.ORDER_TYPE_EXCLUDED_02.equals(orderType)
                || DwdFuiouCandidateOrderHeaderRow.ORDER_TYPE_EXCLUDED_03.equals(orderType)) {
            return invalid("FUIOU_DWD_ORDER_TYPE_EXCLUDED");
        }
        if (!DwdFuiouCandidateOrderHeaderRow.ORDER_TYPE_CANDIDATE.equals(orderType)) {
            return invalid("FUIOU_DWD_ORDER_TYPE_REJECTED");
        }
        FuiouCandidateRow row = new FuiouCandidateRow(
                ods.orderNo(),
                ods.shopId(),
                ods.mchntCd(),
                ods.orderType(),
                ods.channelType(),
                ods.pushType(),
                ods.orderState(),
                ods.orderAmt(),
                ods.payAmt(),
                DwdFuiouCandidateOrderHeaderRow.AMOUNT_UNIT,
                ods.crtTm(),
                DwdFuiouCandidateOrderHeaderRow.TIME_EPOCH,
                DwdFuiouCandidateOrderHeaderRow.DINE_IN_RULE,
                published.datasetVersionId(),
                published.contentDigest());
        try {
            return WorkerExecutionResult.succeeded(mapper.writeValueAsString(
                    new OutputEnvelope(DwdFuiouCandidateOrderHeaderRow.OUTPUT_TYPE, List.of(row))));
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("DATA_TRANSFORM_OUTPUT_SERIALIZATION_FAILED", exception);
        }
    }

    private WorkerExecutionResult transformJdOrderHeader(String orderId) {
        if (jdLookup == null) {
            return invalid("DATA_TRANSFORM_UNKNOWN");
        }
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

    private WorkerExecutionResult transformTaobaoOrderHeader(String orderId) {
        final PublishedTaobaoShangouOdsLookup.PublishedRow<OdsTaobaoShangouOrderRow> anchor;
        try {
            anchor = lookup.requirePublished217(orderId);
        } catch (PublishedTaobaoShangouOdsLookup.LookupException exception) {
            return invalid(safeCode(exception.getMessage()));
        }
        final PublishedTaobaoShangouOdsLookup.PublishedRow<OdsTaobaoOrderDetailQueryRow> detail;
        try {
            detail = lookup.requirePublishedGetOrder(orderId);
        } catch (PublishedTaobaoShangouOdsLookup.LookupException exception) {
            return invalid(safeCode(exception.getMessage()));
        }
        OdsTaobaoShangouOrderRow anchorRow = anchor.row();
        OdsTaobaoOrderDetailQueryRow detailRow = detail.row();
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
        if (body == null || !body.isObject()) {
            return invalid("TAOBAO_DWD_ORDER_DETAIL_JSON_INVALID");
        }
        JsonNode idNode = body.get("id");
        if (idNode != null && !idNode.isNull() && idNode.isValueNode()
                && !orderId.equals(idNode.asText().trim())) {
            return invalid("TAOBAO_DWD_DETAIL_ORDER_ID_MISMATCH");
        }
        String rawStatus = text(body, "status");
        if (rawStatus == null) {
            return invalid("TAOBAO_DWD_ORDER_STATUS_MISSING");
        }
        Long totalPriceCent = integerAmount(body.get("totalPrice"));
        if (totalPriceCent == null) {
            return invalid("TAOBAO_DWD_TOTAL_PRICE_MISSING");
        }
        HeaderRow row = new HeaderRow(
                orderId,
                anchorRow.shopId(),
                anchorRow.sourceAppId(),
                rawStatus,
                DwdTaobaoShangouOrderHeaderRow.STATUS_MAPPING_RULE,
                DwdTaobaoShangouOrderHeaderRow.STATUS_MAPPING_EVIDENCE,
                Long.toString(totalPriceCent),
                DwdTaobaoShangouOrderHeaderRow.AMOUNT_UNIT,
                DwdTaobaoShangouOrderHeaderRow.AMOUNT_SEMANTICS,
                DwdTaobaoShangouOrderHeaderRow.AMOUNT_EVIDENCE,
                DwdTaobaoShangouOrderHeaderRow.JOIN_RULE,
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
                    new OutputEnvelope(DwdTaobaoShangouOrderHeaderRow.OUTPUT_TYPE, List.of(row))));
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("DATA_TRANSFORM_OUTPUT_SERIALIZATION_FAILED", exception);
        }
    }

    private WorkerExecutionResult transformTaobaoOrderItems(String orderId) {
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
                            .map(DataTransformExecutor::toItemOutput)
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

    private static boolean isJsonContentType(String contentType) {
        if (contentType == null) {
            return false;
        }
        String mediaType = contentType.split(";", 2)[0].trim();
        return "application/json".equals(mediaType.toLowerCase(Locale.ROOT));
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

    private record FuiouCandidateRow(
            String order_no,
            String shop_id,
            String mchnt_cd,
            String source_order_type,
            String channel_type,
            String push_type,
            String raw_order_state,
            String order_amt,
            String pay_amt,
            String amount_unit,
            String crt_tm,
            String time_epoch,
            String dine_in_rule,
            String ods_dataset_version_id,
            String ods_content_digest
    ) {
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

    private record HeaderRow(
            String order_id,
            String shop_id,
            String source_app_id,
            String raw_order_status,
            String status_mapping_rule,
            String status_mapping_evidence,
            String total_price_cent,
            String amount_unit,
            String amount_semantics,
            String amount_evidence,
            String join_rule,
            String source_217_dataset_version_id,
            String source_217_task_id,
            String source_217_attempt_id,
            String source_217_fencing_token,
            String source_217_claim_generation,
            String source_217_content_digest,
            String source_detail_dataset_version_id,
            String source_detail_task_id,
            String source_detail_attempt_id,
            String source_detail_fencing_token,
            String source_detail_claim_generation,
            String source_detail_content_digest
    ) {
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
