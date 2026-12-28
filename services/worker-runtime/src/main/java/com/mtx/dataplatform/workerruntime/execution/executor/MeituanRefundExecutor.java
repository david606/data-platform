package com.mtx.dataplatform.workerruntime.execution.executor;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.example.OdsMeituanRefundRow;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 美团代运营部分退款 ODS 的 Executor：把一条已解析的退款回调转成不可变的观察行。
 *
 * <p>独立 taskType {@code MEITUAN_REFUND_OBSERVATION}，不复用订单 Executor。
 * 每条回调恰好一行；{@code agree} 原样落入 {@code raw_notify_type}，不做「到账成功」映射。</p>
 */
@Component
@ConditionalOnProperty(
        prefix = "worker-runtime.executor.meituan-refund",
        name = "enabled",
        havingValue = "true",
        matchIfMissing = true)
public class MeituanRefundExecutor implements WorkerExecutor {

    public static final String TASK_TYPE = "MEITUAN_REFUND_OBSERVATION";
    public static final String SUPPORTED_CALLBACK_TYPE = "refund";
    public static final Set<String> SUPPORTED_NOTIFY_TYPES = Set.of("part", "agree");

    private static final String FAILURE_CATEGORY = "INPUT_VALIDATION";
    private static final int MAX_ID_LENGTH = 128;
    private static final int MAX_APP_ID_LENGTH = 64;
    private static final int MAX_POI_CODE_LENGTH = 64;
    private static final int MAX_NOTIFY_TYPE_LENGTH = 32;
    private static final int MAX_RES_TYPE_LENGTH = 16;

    private final ObjectMapper mapper;

    public MeituanRefundExecutor(ObjectMapper mapper) {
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
            throw new IllegalArgumentException("MEITUAN_REFUND_EXECUTOR_TASK_TYPE_MISMATCH");
        }
        if (context.inputs().size() != 1) {
            return invalid("MEITUAN_REFUND_INPUT_REFERENCE_COUNT_INVALID");
        }

        ResolvedExecutionInput input = context.inputs().get(0);
        if (!isJsonContentType(input.contentType()) || input.contentType().length() > 128) {
            return invalid("MEITUAN_REFUND_INPUT_UNSUPPORTED_CONTENT_TYPE");
        }
        if (isBlank(input.ref()) || input.ref().length() > 512
                || isBlank(input.version()) || input.version().length() > 256) {
            return invalid("MEITUAN_REFUND_INPUT_REFERENCE_INVALID");
        }

        final JsonNode document;
        try {
            document = mapper.reader()
                    .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                    .readTree(input.content());
        } catch (IOException exception) {
            return invalid("MEITUAN_REFUND_INPUT_INVALID_JSON");
        }
        if (document == null || !document.isObject()) {
            return invalid("MEITUAN_REFUND_INPUT_INVALID");
        }

        JsonNode notifyTypeNode = document.get("notifyType");
        if (notifyTypeNode == null || !notifyTypeNode.isTextual() || notifyTypeNode.asText().isBlank()) {
            return invalid("MEITUAN_REFUND_NOTIFY_TYPE_MISSING");
        }
        String callbackType = notifyTypeNode.asText().trim();
        if (!SUPPORTED_CALLBACK_TYPE.equals(callbackType)) {
            return invalid("MEITUAN_REFUND_CALLBACK_TYPE_UNSUPPORTED_" + callbackType);
        }

        JsonNode refundIdNode = document.get("refund_id");
        if (refundIdNode == null || !refundIdNode.isTextual()
                || refundIdNode.asText().isBlank()
                || refundIdNode.asText().length() > MAX_ID_LENGTH) {
            return invalid("MEITUAN_REFUND_REFUND_ID_INVALID");
        }
        JsonNode fields = document.get("fields");
        if (fields == null || !fields.isObject()) {
            return invalid("MEITUAN_REFUND_FIELDS_REQUIRED");
        }

        String orderId = requiredText(fields, "order_id", MAX_ID_LENGTH);
        if (orderId == null) {
            return invalid("MEITUAN_REFUND_ORDER_ID_INVALID");
        }
        String sourceAppId = requiredText(fields, "app_id", MAX_APP_ID_LENGTH);
        if (sourceAppId == null) {
            return invalid("MEITUAN_REFUND_APP_ID_INVALID");
        }
        String poiCode = requiredText(fields, "app_poi_code", MAX_POI_CODE_LENGTH);
        if (poiCode == null) {
            return invalid("MEITUAN_REFUND_POI_CODE_INVALID");
        }
        String rawNotifyType = requiredText(fields, "notify_type", MAX_NOTIFY_TYPE_LENGTH);
        if (rawNotifyType == null) {
            return invalid("MEITUAN_REFUND_RAW_NOTIFY_TYPE_INVALID");
        }
        if (!SUPPORTED_NOTIFY_TYPES.contains(rawNotifyType)) {
            return invalid("MEITUAN_REFUND_NOTIFY_TYPE_UNSUPPORTED");
        }
        String rawResType = requiredText(fields, "res_type", MAX_RES_TYPE_LENGTH);
        if (rawResType == null) {
            return invalid("MEITUAN_REFUND_RAW_RES_TYPE_INVALID");
        }

        final String refundAmountYuan;
        try {
            refundAmountYuan = OdsMeituanRefundRow.normalizeNullableAmount(
                    textOrNull(fields, "money"), "refund_amount_yuan");
        } catch (IllegalArgumentException exception) {
            return invalid(safeCode(exception.getMessage()));
        }

        final String refundCreatedAt;
        final String sourceEventAt;
        try {
            refundCreatedAt = OdsMeituanRefundRow.normalizeInstant(
                    textOrNull(fields, "ctime"), "refund_created_at", false);
            sourceEventAt = OdsMeituanRefundRow.normalizeInstant(
                    textOrNull(fields, "timestamp"), "source_event_at", false);
        } catch (IllegalArgumentException exception) {
            return invalid(safeCode(exception.getMessage()));
        }

        byte[] rawPayload = input.content();
        try {
            MeituanRefundRow row = new MeituanRefundRow(
                    callbackType,
                    refundIdNode.asText(),
                    orderId,
                    sourceAppId,
                    poiCode,
                    rawNotifyType,
                    rawResType,
                    refundAmountYuan,
                    refundCreatedAt,
                    sourceEventAt,
                    input.ref(),
                    input.version(),
                    input.contentType(),
                    sha256(rawPayload));
            return WorkerExecutionResult.succeeded(mapper.writeValueAsString(
                    new MeituanRefundOutput(OdsMeituanRefundRow.OUTPUT_TYPE, List.of(row))));
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("MEITUAN_REFUND_OUTPUT_SERIALIZATION_FAILED", exception);
        }
    }

    private static String requiredText(JsonNode fields, String name, int maxLength) {
        String value = optionalText(fields, name, maxLength);
        return value == null ? null : value;
    }

    private static String optionalText(JsonNode fields, String name, int maxLength) {
        JsonNode node = fields.get(name);
        if (node == null || node.isNull() || !node.isTextual()) {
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
        if (node == null || node.isNull() || !node.isTextual()) {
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
            return "MEITUAN_REFUND_INPUT_INVALID";
        }
        return rawCode.replace(':', '_')
                .replaceAll("[^A-Za-z0-9_.-]", "_")
                .toUpperCase(Locale.ROOT);
    }

    private record MeituanRefundOutput(String output_type, List<MeituanRefundRow> rows) {
    }

    /**
     * 输出正文中的业务行。所有列都必须是 JSON 字符串；可空金额为 JSON null。
     */
    private record MeituanRefundRow(
            String callback_type,
            String refund_id,
            String order_id,
            String source_app_id,
            String poi_code,
            String raw_notify_type,
            String raw_res_type,
            String refund_amount_yuan,
            String refund_created_at,
            String source_event_at,
            String input_ref,
            String input_version,
            String input_content_type,
            String raw_payload_sha256
    ) {
    }
}
