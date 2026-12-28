package com.mtx.dataplatform.workerruntime.execution.executor;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.example.OdsMeituanDeliveryRow;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * 美团非接单配送 ODS 的 Executor：把一条已解析的 440 回调转成不可变的观察行。
 *
 * <p>独立 taskType {@code MEITUAN_DELIVERY_OBSERVATION}，不复用订单 Executor。
 * 只处理 {@code notifyType=440}；其它通知类型明确拒绝，不伪装成配送观察。</p>
 *
 * <p>{@code raw_logistics_status} 保留来源原文，不映射标准履约状态。
 * 配送员姓名、手机号、骑手 userid 不写入输出行。</p>
 */
@Component
@ConditionalOnProperty(
        prefix = "worker-runtime.executor.meituan-delivery",
        name = "enabled",
        havingValue = "true",
        matchIfMissing = true)
public class MeituanDeliveryExecutor implements WorkerExecutor {

    public static final String TASK_TYPE = "MEITUAN_DELIVERY_OBSERVATION";
    public static final String SUPPORTED_CALLBACK_TYPE = "440";

    private static final String FAILURE_CATEGORY = "INPUT_VALIDATION";
    private static final int MAX_ID_LENGTH = 128;
    private static final int MAX_APP_ID_LENGTH = 64;
    private static final int MAX_POI_CODE_LENGTH = 64;
    private static final int MAX_STATUS_LENGTH = 16;
    private static final int MAX_LOGISTICS_CODE_LENGTH = 32;
    private static final Pattern INTEGER_TEXT = Pattern.compile("-?[0-9]{1,18}");

    private final ObjectMapper mapper;

    public MeituanDeliveryExecutor(ObjectMapper mapper) {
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
            throw new IllegalArgumentException("MEITUAN_DELIVERY_EXECUTOR_TASK_TYPE_MISMATCH");
        }
        if (context.inputs().size() != 1) {
            return invalid("MEITUAN_DELIVERY_INPUT_REFERENCE_COUNT_INVALID");
        }

        ResolvedExecutionInput input = context.inputs().get(0);
        if (!isJsonContentType(input.contentType()) || input.contentType().length() > 128) {
            return invalid("MEITUAN_DELIVERY_INPUT_UNSUPPORTED_CONTENT_TYPE");
        }
        if (isBlank(input.ref()) || input.ref().length() > 512
                || isBlank(input.version()) || input.version().length() > 256) {
            return invalid("MEITUAN_DELIVERY_INPUT_REFERENCE_INVALID");
        }

        final JsonNode document;
        try {
            document = mapper.reader()
                    .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                    .readTree(input.content());
        } catch (IOException exception) {
            return invalid("MEITUAN_DELIVERY_INPUT_INVALID_JSON");
        }
        if (document == null || !document.isObject()) {
            return invalid("MEITUAN_DELIVERY_INPUT_INVALID");
        }

        JsonNode notifyTypeNode = document.get("notifyType");
        if (notifyTypeNode == null || !notifyTypeNode.isTextual() || notifyTypeNode.asText().isBlank()) {
            return invalid("MEITUAN_DELIVERY_NOTIFY_TYPE_MISSING");
        }
        String callbackType = notifyTypeNode.asText().trim();
        if (!SUPPORTED_CALLBACK_TYPE.equals(callbackType)) {
            return invalid("MEITUAN_DELIVERY_CALLBACK_TYPE_UNSUPPORTED_" + safeCode(callbackType));
        }

        JsonNode orderIdNode = document.get("order_id");
        if (orderIdNode == null || !orderIdNode.isTextual()
                || orderIdNode.asText().isBlank()
                || orderIdNode.asText().length() > MAX_ID_LENGTH) {
            return invalid("MEITUAN_DELIVERY_ORDER_ID_INVALID");
        }
        JsonNode fields = document.get("fields");
        if (fields == null || !fields.isObject()) {
            return invalid("MEITUAN_DELIVERY_FIELDS_REQUIRED");
        }

        String sourceAppId = requiredText(fields, "app_id", MAX_APP_ID_LENGTH);
        if (sourceAppId == null) {
            return invalid("MEITUAN_DELIVERY_APP_ID_INVALID");
        }
        String poiCode = requiredText(fields, "app_poi_code", MAX_POI_CODE_LENGTH);
        if (poiCode == null) {
            return invalid("MEITUAN_DELIVERY_POI_CODE_INVALID");
        }
        String rawLogisticsStatus = requiredText(fields, "logistics_status", MAX_STATUS_LENGTH);
        if (rawLogisticsStatus == null || !INTEGER_TEXT.matcher(rawLogisticsStatus).matches()) {
            return invalid("MEITUAN_DELIVERY_LOGISTICS_STATUS_INVALID");
        }

        final String logisticsCode;
        try {
            logisticsCode = OdsMeituanDeliveryRow.normalizeNullableText(
                    textOrNull(fields, "logistics_code"), "logistics_code", MAX_LOGISTICS_CODE_LENGTH);
        } catch (IllegalArgumentException exception) {
            return invalid(safeCode(exception.getMessage()));
        }

        final String logisticsStatusAt;
        final String sourceEventAt;
        try {
            logisticsStatusAt = OdsMeituanDeliveryRow.normalizeInstant(
                    textOrNull(fields, "time"), "logistics_status_at", false);
            sourceEventAt = OdsMeituanDeliveryRow.normalizeInstant(
                    textOrNull(fields, "timestamp"), "source_event_at", false);
        } catch (IllegalArgumentException exception) {
            return invalid(safeCode(exception.getMessage()));
        }

        byte[] rawPayload = input.content();
        try {
            MeituanDeliveryRow row = new MeituanDeliveryRow(
                    callbackType,
                    orderIdNode.asText(),
                    sourceAppId,
                    poiCode,
                    rawLogisticsStatus,
                    logisticsCode,
                    logisticsStatusAt,
                    sourceEventAt,
                    input.ref(),
                    input.version(),
                    input.contentType(),
                    sha256(rawPayload));
            return WorkerExecutionResult.succeeded(mapper.writeValueAsString(
                    new MeituanDeliveryOutput(OdsMeituanDeliveryRow.OUTPUT_TYPE, List.of(row))));
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("MEITUAN_DELIVERY_OUTPUT_SERIALIZATION_FAILED", exception);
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
            return "MEITUAN_DELIVERY_INPUT_INVALID";
        }
        return rawCode.replace(':', '_')
                .replaceAll("[^A-Za-z0-9_.-]", "_")
                .toUpperCase(Locale.ROOT);
    }

    private record MeituanDeliveryOutput(String output_type, List<MeituanDeliveryRow> rows) {
    }

    /**
     * 输出正文中的业务行。所有列都必须是 JSON 字符串；可空配送方式为 JSON null。
     */
    private record MeituanDeliveryRow(
            String callback_type,
            String order_id,
            String source_app_id,
            String poi_code,
            String raw_logistics_status,
            String logistics_code,
            String logistics_status_at,
            String source_event_at,
            String input_ref,
            String input_version,
            String input_content_type,
            String raw_payload_sha256
    ) {
    }
}
