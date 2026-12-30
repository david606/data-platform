package com.mtx.dataplatform.workerruntime.execution.executor;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.example.OdsJdOrderDetailQueryRow;
import com.mtx.dataplatform.workerruntime.execution.jd.JdOrderQueryClient;
import com.mtx.dataplatform.workerruntime.execution.jd.JdOrderQueryClient.JdOrderQueryException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;

/**
 * 京东外卖订单详情主动查询 Executor：调用 order/es/query，把响应原文写成独立 ODS 行。
 */
@Component
@ConditionalOnProperty(
        prefix = "worker-runtime.executor.jd-waimai-order-detail-query",
        name = "enabled",
        havingValue = "true",
        matchIfMissing = true)
public class JdWaimaiOrderDetailQueryExecutor implements WorkerExecutor {

    public static final String TASK_TYPE = "JD_WAIMAI_ORDER_DETAIL_QUERY";

    private static final String FAILURE_CATEGORY = "UPSTREAM_QUERY";
    private static final int MAX_ID_LENGTH = 128;
    private static final int MAX_APP_KEY_LENGTH = 64;
    private static final int MAX_REQUEST_ID_LENGTH = 128;

    private final ObjectMapper mapper;
    private final JdOrderQueryClient queryClient;
    private final Clock clock;

    @Autowired
    public JdWaimaiOrderDetailQueryExecutor(ObjectMapper mapper, JdOrderQueryClient queryClient) {
        this(mapper, queryClient, Clock.systemUTC());
    }

    public JdWaimaiOrderDetailQueryExecutor(ObjectMapper mapper, JdOrderQueryClient queryClient, Clock clock) {
        this.mapper = mapper;
        this.queryClient = queryClient;
        this.clock = clock;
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
            throw new IllegalArgumentException("JD_ORDER_DETAIL_QUERY_EXECUTOR_TASK_TYPE_MISMATCH");
        }
        if (context.inputs().size() != 1) {
            return invalid("JD_ORDER_DETAIL_QUERY_INPUT_REFERENCE_COUNT_INVALID");
        }

        ResolvedExecutionInput input = context.inputs().get(0);
        if (!isJsonContentType(input.contentType()) || input.contentType().length() > 128) {
            return invalid("JD_ORDER_DETAIL_QUERY_INPUT_UNSUPPORTED_CONTENT_TYPE");
        }
        if (isBlank(input.ref()) || input.ref().length() > 512
                || isBlank(input.version()) || input.version().length() > 256) {
            return invalid("JD_ORDER_DETAIL_QUERY_INPUT_REFERENCE_INVALID");
        }

        final JsonNode document;
        try {
            document = mapper.reader()
                    .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                    .readTree(input.content());
        } catch (IOException exception) {
            return invalid("JD_ORDER_DETAIL_QUERY_INPUT_INVALID_JSON");
        }
        if (document == null || !document.isObject()) {
            return invalid("JD_ORDER_DETAIL_QUERY_INPUT_INVALID");
        }

        String queryAction = optionalText(document, "queryAction", 64);
        if (!OdsJdOrderDetailQueryRow.QUERY_ACTION_ORDER_ES_QUERY.equals(queryAction)) {
            return invalid("JD_ORDER_DETAIL_QUERY_ACTION_UNSUPPORTED");
        }
        String notifyType = optionalText(document, "notifyType", 32);
        if (!"newOrder".equals(notifyType)) {
            return invalid("JD_ORDER_DETAIL_QUERY_TRIGGER_TYPE_UNSUPPORTED");
        }
        String orderId = optionalText(document, "order_id", MAX_ID_LENGTH);
        if (orderId == null) {
            return invalid("JD_ORDER_DETAIL_QUERY_ORDER_ID_INVALID");
        }
        String sourceEventId = optionalText(document, "sourceEventId", MAX_ID_LENGTH);
        if (sourceEventId == null) {
            return invalid("JD_ORDER_DETAIL_QUERY_TRIGGER_SOURCE_EVENT_ID_INVALID");
        }
        JsonNode fields = document.get("fields");
        if (fields == null || !fields.isObject()) {
            return invalid("JD_ORDER_DETAIL_QUERY_FIELDS_REQUIRED");
        }
        String sourceAppKey = optionalText(fields, "appKey", MAX_APP_KEY_LENGTH);
        if (sourceAppKey == null) {
            return invalid("JD_ORDER_DETAIL_QUERY_APP_KEY_INVALID");
        }
        String requestId = optionalText(fields, "requestId", MAX_REQUEST_ID_LENGTH);
        if (requestId == null) {
            return invalid("JD_ORDER_DETAIL_QUERY_REQUEST_ID_INVALID");
        }

        final JdOrderQueryClient.QueryResponse response;
        try {
            response = queryClient.queryOrder(orderId);
        } catch (JdOrderQueryException exception) {
            return invalid(safeCode(exception.getMessage()));
        }
        if (response.body().length() > 65533) {
            return invalid("JD_ORDER_DETAIL_QUERY_RESPONSE_TOO_LARGE");
        }

        String queriedAt = clock.instant().toString();
        try {
            QueryRow row = new QueryRow(
                    orderId,
                    sourceEventId,
                    requestId,
                    sourceAppKey,
                    OdsJdOrderDetailQueryRow.QUERY_ACTION_ORDER_ES_QUERY,
                    queriedAt,
                    Integer.toString(response.httpStatus()),
                    response.body(),
                    sha256(response.body().getBytes(StandardCharsets.UTF_8)),
                    input.ref(),
                    input.version(),
                    input.contentType(),
                    sha256(input.content()));
            return WorkerExecutionResult.succeeded(mapper.writeValueAsString(
                    new QueryOutput(OdsJdOrderDetailQueryRow.OUTPUT_TYPE, List.of(row))));
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("JD_ORDER_DETAIL_QUERY_OUTPUT_SERIALIZATION_FAILED", exception);
        }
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
        return WorkerExecutionResult.failed(FAILURE_CATEGORY, safeCode(safeErrorCode));
    }

    static String safeCode(String rawCode) {
        if (rawCode == null || rawCode.isBlank()) {
            return "JD_ORDER_DETAIL_QUERY_FAILED";
        }
        return rawCode.replace(':', '_')
                .replaceAll("[^A-Za-z0-9_.-]", "_")
                .toUpperCase(Locale.ROOT);
    }

    private record QueryOutput(String output_type, List<QueryRow> rows) {
    }

    private record QueryRow(
            String order_id,
            String trigger_source_event_id,
            String trigger_request_id,
            String source_app_key,
            String query_action,
            String queried_at,
            String query_http_status,
            String query_response_json,
            String query_response_sha256,
            String input_ref,
            String input_version,
            String input_content_type,
            String raw_payload_sha256
    ) {
    }
}
