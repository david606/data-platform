package com.mtx.dataplatform.workerruntime.execution.executor;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.example.OdsMeituanMealRow;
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
 * 美团出餐 ODS 的 Executor：把一条已解析的 855 或 969 回调转成不可变的观察行。
 *
 * <p>独立 taskType {@code MEITUAN_MEAL_OBSERVATION}，不复用订单或配送 Executor。
 * 855 与 969 共用本链路，但必须分别保存为独立观察；其它通知类型明确拒绝。</p>
 *
 * <p>855 保留 {@code food_done_status} / {@code on_time_status} 原文，不映射履约状态。
 * 969 只保存已证实的 {@code source} / {@code wm_order_id_view}，不做未经证实的枚举映射。
 * 不得伪造出餐完成时间或把两类通知合并成同一业务状态。</p>
 */
@Component
@ConditionalOnProperty(
        prefix = "worker-runtime.executor.meituan-meal",
        name = "enabled",
        havingValue = "true",
        matchIfMissing = true)
public class MeituanMealExecutor implements WorkerExecutor {

    public static final String TASK_TYPE = "MEITUAN_MEAL_OBSERVATION";
    public static final String CALLBACK_MEAL_ASSESSMENT = "855";
    public static final String CALLBACK_MEAL_DONE = "969";

    private static final String FAILURE_CATEGORY = "INPUT_VALIDATION";
    private static final int MAX_ID_LENGTH = 128;
    private static final int MAX_APP_ID_LENGTH = 64;
    private static final int MAX_POI_CODE_LENGTH = 64;
    private static final int MAX_STATUS_LENGTH = 16;
    private static final int MAX_REASON_LENGTH = 32;
    private static final Pattern INTEGER_TEXT = Pattern.compile("-?[0-9]{1,18}");

    private final ObjectMapper mapper;

    public MeituanMealExecutor(ObjectMapper mapper) {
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
            throw new IllegalArgumentException("MEITUAN_MEAL_EXECUTOR_TASK_TYPE_MISMATCH");
        }
        if (context.inputs().size() != 1) {
            return invalid("MEITUAN_MEAL_INPUT_REFERENCE_COUNT_INVALID");
        }

        ResolvedExecutionInput input = context.inputs().get(0);
        if (!isJsonContentType(input.contentType()) || input.contentType().length() > 128) {
            return invalid("MEITUAN_MEAL_INPUT_UNSUPPORTED_CONTENT_TYPE");
        }
        if (isBlank(input.ref()) || input.ref().length() > 512
                || isBlank(input.version()) || input.version().length() > 256) {
            return invalid("MEITUAN_MEAL_INPUT_REFERENCE_INVALID");
        }

        final JsonNode document;
        try {
            document = mapper.reader()
                    .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                    .readTree(input.content());
        } catch (IOException exception) {
            return invalid("MEITUAN_MEAL_INPUT_INVALID_JSON");
        }
        if (document == null || !document.isObject()) {
            return invalid("MEITUAN_MEAL_INPUT_INVALID");
        }

        JsonNode notifyTypeNode = document.get("notifyType");
        if (notifyTypeNode == null || !notifyTypeNode.isTextual() || notifyTypeNode.asText().isBlank()) {
            return invalid("MEITUAN_MEAL_NOTIFY_TYPE_MISSING");
        }
        String callbackType = notifyTypeNode.asText().trim();
        if (!CALLBACK_MEAL_ASSESSMENT.equals(callbackType) && !CALLBACK_MEAL_DONE.equals(callbackType)) {
            return invalid("MEITUAN_MEAL_CALLBACK_TYPE_UNSUPPORTED_" + safeCode(callbackType));
        }

        JsonNode orderIdNode = document.get("order_id");
        if (orderIdNode == null || !orderIdNode.isTextual()
                || orderIdNode.asText().isBlank()
                || orderIdNode.asText().length() > MAX_ID_LENGTH) {
            return invalid("MEITUAN_MEAL_ORDER_ID_INVALID");
        }
        JsonNode fields = document.get("fields");
        if (fields == null || !fields.isObject()) {
            return invalid("MEITUAN_MEAL_FIELDS_REQUIRED");
        }

        String sourceAppId = requiredText(fields, "app_id", MAX_APP_ID_LENGTH);
        if (sourceAppId == null) {
            return invalid("MEITUAN_MEAL_APP_ID_INVALID");
        }
        String poiCode = requiredText(fields, "app_poi_code", MAX_POI_CODE_LENGTH);
        if (poiCode == null) {
            return invalid("MEITUAN_MEAL_POI_CODE_INVALID");
        }

        final String sourceEventAt;
        try {
            sourceEventAt = OdsMeituanMealRow.normalizeInstant(
                    textOrNull(fields, "timestamp"), "source_event_at", false);
        } catch (IllegalArgumentException exception) {
            return invalid(safeCode(exception.getMessage()));
        }

        final String foodDoneStatus;
        final String onTimeStatus;
        final String notOnTimeReasonType;
        final String mealUpdatedAt;
        final String rawSource;
        final String wmOrderIdView;
        if (CALLBACK_MEAL_ASSESSMENT.equals(callbackType)) {
            foodDoneStatus = requiredText(fields, "food_done_status", MAX_STATUS_LENGTH);
            if (foodDoneStatus == null || !INTEGER_TEXT.matcher(foodDoneStatus).matches()) {
                return invalid("MEITUAN_MEAL_FOOD_DONE_STATUS_INVALID");
            }
            onTimeStatus = requiredText(fields, "on_time_status", MAX_STATUS_LENGTH);
            if (onTimeStatus == null || !INTEGER_TEXT.matcher(onTimeStatus).matches()) {
                return invalid("MEITUAN_MEAL_ON_TIME_STATUS_INVALID");
            }
            try {
                notOnTimeReasonType = OdsMeituanMealRow.normalizeNullableText(
                        textOrNull(fields, "not_on_time_reason_type"),
                        "not_on_time_reason_type", MAX_REASON_LENGTH);
                mealUpdatedAt = OdsMeituanMealRow.normalizeInstant(
                        textOrNull(fields, "update_time"), "meal_updated_at", true);
            } catch (IllegalArgumentException exception) {
                return invalid(safeCode(exception.getMessage()));
            }
            rawSource = null;
            wmOrderIdView = null;
        } else {
            rawSource = requiredText(fields, "source", MAX_STATUS_LENGTH);
            if (rawSource == null) {
                return invalid("MEITUAN_MEAL_SOURCE_INVALID");
            }
            wmOrderIdView = requiredText(fields, "wm_order_id_view", MAX_ID_LENGTH);
            if (wmOrderIdView == null) {
                return invalid("MEITUAN_MEAL_WM_ORDER_ID_VIEW_INVALID");
            }
            foodDoneStatus = null;
            onTimeStatus = null;
            notOnTimeReasonType = null;
            mealUpdatedAt = null;
        }

        byte[] rawPayload = input.content();
        try {
            MeituanMealRow row = new MeituanMealRow(
                    callbackType,
                    orderIdNode.asText(),
                    sourceAppId,
                    poiCode,
                    foodDoneStatus,
                    onTimeStatus,
                    notOnTimeReasonType,
                    mealUpdatedAt,
                    rawSource,
                    wmOrderIdView,
                    sourceEventAt,
                    input.ref(),
                    input.version(),
                    input.contentType(),
                    sha256(rawPayload));
            return WorkerExecutionResult.succeeded(mapper.writeValueAsString(
                    new MeituanMealOutput(OdsMeituanMealRow.OUTPUT_TYPE, List.of(row))));
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("MEITUAN_MEAL_OUTPUT_SERIALIZATION_FAILED", exception);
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
            return "MEITUAN_MEAL_INPUT_INVALID";
        }
        return rawCode.replace(':', '_')
                .replaceAll("[^A-Za-z0-9_.-]", "_")
                .toUpperCase(Locale.ROOT);
    }

    private record MeituanMealOutput(String output_type, List<MeituanMealRow> rows) {
    }

    /**
     * 输出正文中的业务行。所有列都必须是 JSON 字符串；类型专属缺席列为 JSON null。
     */
    private record MeituanMealRow(
            String callback_type,
            String order_id,
            String source_app_id,
            String poi_code,
            String food_done_status,
            String on_time_status,
            String not_on_time_reason_type,
            String meal_updated_at,
            String raw_source,
            String wm_order_id_view,
            String source_event_at,
            String input_ref,
            String input_version,
            String input_content_type,
            String raw_payload_sha256
    ) {
    }
}
