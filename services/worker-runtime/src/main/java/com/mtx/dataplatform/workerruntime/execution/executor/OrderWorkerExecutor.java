package com.mtx.dataplatform.workerruntime.execution.executor;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.util.List;
import java.util.Locale;

/**
 * First concrete pipeline executor: validates the minimal raw-order contract and
 * emits the published Worker output shape. Storage and Task state remain Runner-owned.
 */
@Component
@ConditionalOnProperty(
        prefix = "worker-runtime.executor.mock",
        name = "enabled",
        havingValue = "false",
        matchIfMissing = true)
public class OrderWorkerExecutor implements WorkerExecutor {

    private static final String TASK_TYPE = "PIPELINE_EXECUTION";
    private static final String FAILURE_CATEGORY = "INPUT_VALIDATION";

    private final ObjectMapper mapper;

    public OrderWorkerExecutor(ObjectMapper mapper) {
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
            throw new IllegalArgumentException("ORDER_EXECUTOR_TASK_TYPE_MISMATCH");
        }
        if (context.inputs().size() != 1) {
            return invalid("ORDER_INPUT_REFERENCE_COUNT_INVALID");
        }

        ResolvedExecutionInput input = context.inputs().get(0);
        if (!isJsonContentType(input.contentType())) {
            return invalid("ORDER_INPUT_UNSUPPORTED_CONTENT_TYPE");
        }

        final JsonNode document;
        try {
            document = mapper.reader()
                    .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                    .readTree(input.content());
        } catch (IOException exception) {
            return invalid("ORDER_INPUT_INVALID_JSON");
        }
        if (document == null || !document.isObject()) {
            return invalid("ORDER_INPUT_INVALID");
        }

        JsonNode orderIdNode = document.get("order_id");
        if (orderIdNode == null || !orderIdNode.isTextual() || orderIdNode.asText().isBlank()) {
            return invalid("ORDER_ID_REQUIRED");
        }

        try {
            // The first POC standardizes only the order identifier; provider-specific
            // fields remain available in the immutable raw Ingestion evidence.
            return WorkerExecutionResult.succeeded(mapper.writeValueAsString(
                    new OrderOutput(List.of(new OrderRow(orderIdNode.asText())))));
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("ORDER_OUTPUT_SERIALIZATION_FAILED", exception);
        }
    }

    private static boolean isJsonContentType(String contentType) {
        if (contentType == null) {
            return false;
        }
        String mediaType = contentType.split(";", 2)[0].trim();
        return "application/json".equals(mediaType.toLowerCase(Locale.ROOT));
    }

    private static WorkerExecutionResult invalid(String safeErrorCode) {
        return WorkerExecutionResult.failed(FAILURE_CATEGORY, safeErrorCode);
    }

    private record OrderOutput(List<OrderRow> rows) {}

    private record OrderRow(String order_id) {}
}
