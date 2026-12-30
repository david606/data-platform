package com.mtx.dataplatform.workerruntime.execution.executor;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.transform.DataTransformReference;
import com.mtx.dataplatform.workerruntime.execution.transform.DataTransformHandler;
import com.mtx.dataplatform.workerruntime.execution.transform.DataTransformRegistry;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Objects;

/**
 * 通用 {@code DATA_TRANSFORM} 分派。按规范化命令中的 {@code transformId} 查找 Handler。
 *
 * <p>本类不引用渠道契约或 Lookup。未注册的 {@code transformId} 返回
 * {@code DATA_TRANSFORM_UNKNOWN}，不写业务事实。</p>
 */
public class DataTransformExecutor implements WorkerExecutor {

    public static final String TASK_TYPE = "DATA_TRANSFORM";

    private static final String FAILURE_CATEGORY = "TRANSFORM_VALIDATION";

    private final ObjectMapper mapper;
    private final DataTransformRegistry registry;

    public DataTransformExecutor(ObjectMapper mapper, DataTransformRegistry registry) {
        this.mapper = Objects.requireNonNull(mapper, "mapper");
        this.registry = Objects.requireNonNull(registry, "registry");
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
        if (!expected.equals(new String(input.content(), StandardCharsets.UTF_8))) {
            return invalid("DATA_TRANSFORM_COMMAND_CANONICAL_MISMATCH");
        }
        DataTransformHandler handler = registry.resolve(transformId);
        if (handler == null) {
            return invalid("DATA_TRANSFORM_UNKNOWN");
        }
        return handler.transform(orderId);
    }

    private static String text(JsonNode document, String field) {
        JsonNode node = document.get(field);
        if (node == null || node.isNull() || !node.isValueNode()) {
            return null;
        }
        String value = node.asText().trim();
        return value.isBlank() ? null : value;
    }

    private static boolean isJsonContentType(String contentType) {
        if (contentType == null) {
            return false;
        }
        String mediaType = contentType.split(";", 2)[0].trim();
        return "application/json".equals(mediaType.toLowerCase(Locale.ROOT));
    }

    private static WorkerExecutionResult invalid(String errorCode) {
        return WorkerExecutionResult.failed(FAILURE_CATEGORY, errorCode);
    }
}
