package com.mtx.dataplatform.workerruntime.execution.executor;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.example.DwdTaobaoShangouOrderHeaderRow;
import com.mtx.dataplatform.contracts.example.OdsTaobaoOrderDetailQueryRow;
import com.mtx.dataplatform.contracts.example.OdsTaobaoShangouOrderRow;
import com.mtx.dataplatform.contracts.transform.DataTransformReference;
import com.mtx.dataplatform.workerruntime.execution.taobao.PublishedTaobaoShangouOdsLookup;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.util.List;
import java.util.Locale;

/**
 * 通用 {@code DATA_TRANSFORM}。通过命令 JSON 的 {@code transformId} 选择白名单转换。
 *
 * <p>当前白名单仅 {@link DwdTaobaoShangouOrderHeaderRow#TRANSFORM_ID}。
 * 读取已发布 217 与已发布 getOrder，不走 {@code ods-row://} 未发布行。</p>
 */
@Component
@ConditionalOnBean(PublishedTaobaoShangouOdsLookup.class)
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

    public DataTransformExecutor(ObjectMapper mapper, PublishedTaobaoShangouOdsLookup lookup) {
        this.mapper = mapper;
        this.lookup = lookup;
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
        if (!DwdTaobaoShangouOrderHeaderRow.TRANSFORM_ID.equals(transformId)) {
            return invalid("DATA_TRANSFORM_UNKNOWN");
        }
        return transformTaobaoOrderHeader(orderId);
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
}
