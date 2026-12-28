package com.mtx.dataplatform.workerruntime.execution.executor;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.example.OdsTaobaoShangouOrderRow;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;

/**
 * 淘宝闪购 217 ODS 的 Executor：把一条已解析的订单生效回调转成不可变的观察行。
 *
 * <p>独立 taskType {@code TAOBAO_SHANGOU_ORDER_OBSERVATION}，不复用任何美团 Executor。
 * 只处理 217。订单号取根层 {@code order_id}（来源 {@code message.id}）。
 * 不推导订单状态，不补查订单详情。</p>
 */
@Component
@ConditionalOnProperty(
        prefix = "worker-runtime.executor.taobao-shangou-order",
        name = "enabled",
        havingValue = "true",
        matchIfMissing = true)
public class TaobaoShangouOrderExecutor implements WorkerExecutor {

    public static final String TASK_TYPE = "TAOBAO_SHANGOU_ORDER_OBSERVATION";
    public static final String CALLBACK_TYPE = "217";

    private static final String FAILURE_CATEGORY = "INPUT_VALIDATION";
    private static final int MAX_ID_LENGTH = 128;
    private static final int MAX_APP_ID_LENGTH = 64;
    private static final int MAX_SHOP_ID_LENGTH = 64;
    private static final int MAX_REQUEST_ID_LENGTH = 128;

    private final ObjectMapper mapper;

    public TaobaoShangouOrderExecutor(ObjectMapper mapper) {
        this.mapper = mapper;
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
            throw new IllegalArgumentException("TAOBAO_SHANGOU_ORDER_EXECUTOR_TASK_TYPE_MISMATCH");
        }
        if (context.inputs().size() != 1) {
            return invalid("TAOBAO_SHANGOU_ORDER_INPUT_REFERENCE_COUNT_INVALID");
        }

        ResolvedExecutionInput input = context.inputs().get(0);
        if (!isJsonContentType(input.contentType()) || input.contentType().length() > 128) {
            return invalid("TAOBAO_SHANGOU_ORDER_INPUT_UNSUPPORTED_CONTENT_TYPE");
        }
        if (isBlank(input.ref()) || input.ref().length() > 512
                || isBlank(input.version()) || input.version().length() > 256) {
            return invalid("TAOBAO_SHANGOU_ORDER_INPUT_REFERENCE_INVALID");
        }

        final JsonNode document;
        try {
            document = mapper.reader()
                    .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                    .readTree(input.content());
        } catch (IOException exception) {
            return invalid("TAOBAO_SHANGOU_ORDER_INPUT_INVALID_JSON");
        }
        if (document == null || !document.isObject()) {
            return invalid("TAOBAO_SHANGOU_ORDER_INPUT_INVALID");
        }

        JsonNode notifyTypeNode = document.get("notifyType");
        if (notifyTypeNode == null || !notifyTypeNode.isTextual() || notifyTypeNode.asText().isBlank()) {
            return invalid("TAOBAO_SHANGOU_ORDER_NOTIFY_TYPE_MISSING");
        }
        String callbackType = notifyTypeNode.asText().trim();
        if (!CALLBACK_TYPE.equals(callbackType)) {
            return invalid("TAOBAO_SHANGOU_ORDER_CALLBACK_TYPE_UNSUPPORTED_" + safeCode(callbackType));
        }

        JsonNode orderIdNode = document.get("order_id");
        if (orderIdNode == null || !orderIdNode.isTextual()
                || orderIdNode.asText().isBlank()
                || orderIdNode.asText().length() > MAX_ID_LENGTH) {
            return invalid("TAOBAO_SHANGOU_ORDER_ORDER_ID_INVALID");
        }
        JsonNode fields = document.get("fields");
        if (fields == null || !fields.isObject()) {
            return invalid("TAOBAO_SHANGOU_ORDER_FIELDS_REQUIRED");
        }
        JsonNode structured = document.get("structured");
        JsonNode message = structured == null ? null : structured.get("message");
        if (message == null || !message.isObject()) {
            return invalid("TAOBAO_SHANGOU_ORDER_MESSAGE_REQUIRED");
        }

        String sourceAppId = requiredText(fields, "appId", MAX_APP_ID_LENGTH);
        if (sourceAppId == null) {
            return invalid("TAOBAO_SHANGOU_ORDER_APP_ID_INVALID");
        }
        String requestId = requiredText(fields, "requestId", MAX_REQUEST_ID_LENGTH);
        if (requestId == null) {
            return invalid("TAOBAO_SHANGOU_ORDER_REQUEST_ID_INVALID");
        }

        String messageOrderId = optionalText(message, "id", MAX_ID_LENGTH);
        if (messageOrderId == null || !messageOrderId.equals(orderIdNode.asText().trim())) {
            return invalid("TAOBAO_SHANGOU_ORDER_ORDER_ID_MISMATCH");
        }

        final String shopId;
        try {
            shopId = OdsTaobaoShangouOrderRow.normalizeNullableText(
                    optionalText(message, "shopId", MAX_SHOP_ID_LENGTH),
                    "shop_id", MAX_SHOP_ID_LENGTH);
        } catch (IllegalArgumentException exception) {
            return invalid(safeCode(exception.getMessage()));
        }

        final String sourceEventAt;
        try {
            sourceEventAt = OdsTaobaoShangouOrderRow.normalizeInstant(
                    textOrNull(fields, "timestamp"), "source_event_at", false);
        } catch (IllegalArgumentException exception) {
            return invalid(safeCode(exception.getMessage()));
        }

        byte[] rawPayload = input.content();
        try {
            TaobaoShangouOrderRow row = new TaobaoShangouOrderRow(
                    callbackType,
                    orderIdNode.asText().trim(),
                    sourceAppId,
                    shopId,
                    requestId,
                    sourceEventAt,
                    input.ref(),
                    input.version(),
                    input.contentType(),
                    sha256(rawPayload));
            return WorkerExecutionResult.succeeded(mapper.writeValueAsString(
                    new TaobaoShangouOrderOutput(OdsTaobaoShangouOrderRow.OUTPUT_TYPE, List.of(row))));
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("TAOBAO_SHANGOU_ORDER_OUTPUT_SERIALIZATION_FAILED", exception);
        }
    }

    private static String requiredText(JsonNode fields, String name, int maxLength) {
        return optionalText(fields, name, maxLength);
    }

    private static String optionalText(JsonNode fields, String name, int maxLength) {
        JsonNode node = fields.get(name);
        if (node == null || node.isNull() || !node.isValueNode()) {
            return null;
        }
        String value = node.asText().trim();
        if (value.isBlank() || value.length() > maxLength) {
            return null;
        }
        return value;
    }

    private static String textOrNull(JsonNode fields, String name) {
        JsonNode node = fields.get(name);
        if (node == null || node.isNull() || !node.isValueNode()) {
            return null;
        }
        String value = node.asText();
        return value == null || value.isBlank() ? null : value.trim();
    }

    private static boolean isJsonContentType(String contentType) {
        if (contentType == null) {
            return false;
        }
        String mediaType = contentType.split(";", 2)[0].trim();
        return "application/json".equals(mediaType.toLowerCase(Locale.ROOT));
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private static String sha256(byte[] content) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }

    private static WorkerExecutionResult invalid(String safeErrorCode) {
        return WorkerExecutionResult.failed(FAILURE_CATEGORY, safeErrorCode);
    }

    static String safeCode(String rawCode) {
        if (rawCode == null || rawCode.isBlank()) {
            return "TAOBAO_SHANGOU_ORDER_INPUT_INVALID";
        }
        return rawCode.replace(':', '_')
                .replaceAll("[^A-Za-z0-9_.-]", "_")
                .toUpperCase(Locale.ROOT);
    }

    private record TaobaoShangouOrderOutput(String output_type, List<TaobaoShangouOrderRow> rows) {
    }

    private record TaobaoShangouOrderRow(
            String callback_type,
            String order_id,
            String source_app_id,
            String shop_id,
            String request_id,
            String source_event_at,
            String input_ref,
            String input_version,
            String input_content_type,
            String raw_payload_sha256
    ) {
    }
}
