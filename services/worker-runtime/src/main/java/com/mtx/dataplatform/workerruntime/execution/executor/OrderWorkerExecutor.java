package com.mtx.dataplatform.workerruntime.execution.executor;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.poc.OdsOrderPocRow;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;

/**
 * First concrete pipeline executor: validates one resolved raw-order input and emits
 * the immutable ODS Order POC contract. Storage and Task state remain Runner-owned.
 */
@Component
@ConditionalOnProperty(
        prefix = "worker-runtime.executor.mock",
        name = "enabled",
        havingValue = "false",
        matchIfMissing = true)
public class OrderWorkerExecutor implements WorkerExecutor {

    static final String OUTPUT_TYPE = OdsOrderPocRow.OUTPUT_TYPE;
    private static final String TASK_TYPE = "PIPELINE_EXECUTION";
    private static final String FAILURE_CATEGORY = "INPUT_VALIDATION";
    private static final int MAX_ORDER_ID_LENGTH = 128;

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
        if (!isJsonContentType(input.contentType()) || input.contentType().length() > 128) {
            return invalid("ORDER_INPUT_UNSUPPORTED_CONTENT_TYPE");
        }
        if (isBlank(input.ref()) || input.ref().length() > 512
                || isBlank(input.version()) || input.version().length() > 256) {
            return invalid("ORDER_INPUT_REFERENCE_INVALID");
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
        if (orderIdNode == null || !orderIdNode.isTextual()
                || orderIdNode.asText().isBlank()
                || orderIdNode.asText().length() > MAX_ORDER_ID_LENGTH) {
            return invalid("ORDER_ID_INVALID");
        }

        byte[] rawPayload = input.content();
        try {
            // 该摘要基于已由 Resolver 校验的原始字节计算，不对 JSON 重新序列化。
            OrderRow row = new OrderRow(
                    orderIdNode.asText(),
                    input.ref(),
                    input.version(),
                    input.contentType(),
                    sha256(rawPayload)
            );
            return WorkerExecutionResult.succeeded(mapper.writeValueAsString(
                    new OrderOutput(OUTPUT_TYPE, List.of(row))));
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

    private record OrderOutput(String output_type, List<OrderRow> rows) {}

    private record OrderRow(
            String order_id,
            String input_ref,
            String input_version,
            String input_content_type,
            String raw_payload_sha256
    ) {}
}
