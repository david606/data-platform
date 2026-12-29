package com.mtx.dataplatform.workerruntime.execution.executor;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.example.OdsJdNewOrderRow;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;

/**
 * 京东 newOrder ODS 的 Executor。
 *
 * <p>独立 taskType {@code JD_NEWORDER_OBSERVATION}。只保存 billId/statusId/timestamp/
 * messageType/appKey 的原始值与溯源字段。不映射订单状态，不做主动查询，不处理其它 21 类消息。</p>
 */
@Component
@ConditionalOnProperty(
        prefix = "worker-runtime.executor.jd-new-order",
        name = "enabled",
        havingValue = "true",
        matchIfMissing = true)
public class JdNewOrderExecutor implements WorkerExecutor {

    public static final String TASK_TYPE = "JD_NEWORDER_OBSERVATION";

    private static final String FAILURE_CATEGORY = "INPUT_VALIDATION";
    private static final int MAX_BILL_ID_LENGTH = 128;
    private static final int MAX_STATUS_LENGTH = 32;
    private static final int MAX_TIMESTAMP_LENGTH = 32;
    private static final int MAX_MESSAGE_TYPE_LENGTH = 64;
    private static final int MAX_APP_KEY_LENGTH = 64;
    private static final int MAX_ENCRYPTED_LENGTH = 8;

    private final ObjectMapper mapper;

    public JdNewOrderExecutor(ObjectMapper mapper) {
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
            throw new IllegalArgumentException("JD_NEW_ORDER_EXECUTOR_TASK_TYPE_MISMATCH");
        }
        if (context.inputs().size() != 1) {
            return invalid("JD_NEW_ORDER_INPUT_REFERENCE_COUNT_INVALID");
        }

        ResolvedExecutionInput input = context.inputs().get(0);
        if (!isJsonContentType(input.contentType()) || input.contentType().length() > 128) {
            return invalid("JD_NEW_ORDER_INPUT_UNSUPPORTED_CONTENT_TYPE");
        }
        if (isBlank(input.ref()) || input.ref().length() > 512
                || isBlank(input.version()) || input.version().length() > 256) {
            return invalid("JD_NEW_ORDER_INPUT_REFERENCE_INVALID");
        }

        final JsonNode document;
        try {
            document = mapper.reader()
                    .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                    .readTree(input.content());
        } catch (IOException exception) {
            return invalid("JD_NEW_ORDER_INPUT_INVALID_JSON");
        }
        if (document == null || !document.isObject()) {
            return invalid("JD_NEW_ORDER_INPUT_INVALID");
        }

        String billId = requiredText(document, "bill_id", MAX_BILL_ID_LENGTH);
        String sourceStatus = requiredText(document, "source_status", MAX_STATUS_LENGTH);
        String sourceTimestamp = requiredText(document, "source_timestamp", MAX_TIMESTAMP_LENGTH);
        String messageType = requiredText(document, "message_type", MAX_MESSAGE_TYPE_LENGTH);
        String appKey = requiredText(document, "app_key", MAX_APP_KEY_LENGTH);
        String encrypted = requiredText(document, "encrypted", MAX_ENCRYPTED_LENGTH);
        if (billId == null) {
            return invalid("JD_NEW_ORDER_BILL_ID_INVALID");
        }
        if (sourceStatus == null) {
            return invalid("JD_NEW_ORDER_SOURCE_STATUS_INVALID");
        }
        if (sourceTimestamp == null) {
            return invalid("JD_NEW_ORDER_SOURCE_TIMESTAMP_INVALID");
        }
        if (messageType == null) {
            return invalid("JD_NEW_ORDER_MESSAGE_TYPE_INVALID");
        }
        if (!"newOrder".equals(messageType)) {
            return invalid("JD_NEW_ORDER_MESSAGE_TYPE_UNSUPPORTED_" + safeCode(messageType));
        }
        if (appKey == null) {
            return invalid("JD_NEW_ORDER_APP_KEY_INVALID");
        }
        if (encrypted == null || (!"true".equals(encrypted) && !"false".equals(encrypted))) {
            return invalid("JD_NEW_ORDER_ENCRYPTED_INVALID");
        }

        byte[] rawPayload = input.content();
        try {
            JdNewOrderRow row = new JdNewOrderRow(
                    billId, sourceStatus, sourceTimestamp, messageType, appKey, encrypted,
                    input.ref(), input.version(), input.contentType(), sha256(rawPayload));
            return WorkerExecutionResult.succeeded(mapper.writeValueAsString(
                    new JdNewOrderOutput(OdsJdNewOrderRow.OUTPUT_TYPE, List.of(row))));
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("JD_NEW_ORDER_OUTPUT_SERIALIZATION_FAILED", exception);
        }
    }

    private static String requiredText(JsonNode fields, String name, int maxLength) {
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
            return "JD_NEW_ORDER_INPUT_INVALID";
        }
        return rawCode.replace(':', '_')
                .replaceAll("[^A-Za-z0-9_.-]", "_")
                .toUpperCase(Locale.ROOT);
    }

    private record JdNewOrderOutput(String output_type, List<JdNewOrderRow> rows) {
    }

    private record JdNewOrderRow(
            String bill_id,
            String source_status,
            String source_timestamp,
            String message_type,
            String app_key,
            String encrypted,
            String input_ref,
            String input_version,
            String input_content_type,
            String raw_payload_sha256
    ) {
    }
}
