package com.mtx.dataplatform.workerruntime.execution.transform;

import com.mtx.dataplatform.contracts.TaskExecutionRequestedPayload.ImmutableReference;
import com.mtx.dataplatform.contracts.transform.DataTransformReference;
import com.mtx.dataplatform.workerruntime.execution.ExecutionRegistrationSnapshotLoader;
import com.mtx.dataplatform.workerruntime.execution.executor.ResolvedExecutionInput;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * 解析 {@code data-transform://{transformId}/{orderId}}，物化转换命令 JSON。
 *
 * <p>不读 ODS。渠道转换逻辑在 {@code DATA_TRANSFORM} Executor 内。</p>
 */
@Component
public class DataTransformInputResolver {

    private static final Logger log = LoggerFactory.getLogger(DataTransformInputResolver.class);
    private static final String CONTENT_TYPE = "application/json";

    public static boolean supports(String ref) {
        return ref != null && ref.startsWith(DataTransformReference.SCHEME);
    }

    public List<ResolvedExecutionInput> resolve(
            ExecutionRegistrationSnapshotLoader.ExecutionSnapshot snapshot) {
        if (snapshot == null || snapshot.inputRefs() == null || snapshot.inputRefs().size() != 1) {
            throw new DataTransformResolutionException("DATA_TRANSFORM_INPUT_REFERENCE_COUNT_INVALID");
        }
        ImmutableReference reference = snapshot.inputRefs().get(0);
        if (reference == null || reference.ref() == null || reference.version() == null) {
            throw new DataTransformResolutionException("DATA_TRANSFORM_INPUT_REFERENCE_INVALID");
        }
        final DataTransformReference target;
        try {
            target = DataTransformReference.parse(reference.ref());
        } catch (IllegalArgumentException exception) {
            throw new DataTransformResolutionException(
                    "DATA_TRANSFORM_INPUT_REFERENCE_UNSUPPORTED:" + exception.getMessage(), exception);
        }
        String content = DataTransformReference.canonicalCommandJson(target.transformId(), target.orderId());
        String digest = DataTransformReference.version(target.transformId(), target.orderId());
        if (!digest.equals(reference.version())) {
            throw new DataTransformResolutionException("DATA_TRANSFORM_CONTENT_DIGEST_MISMATCH");
        }
        log.debug("DATA_TRANSFORM command resolved: transformId={} orderIdLength={}",
                target.transformId(), target.orderId().length());
        return List.of(new ResolvedExecutionInput(
                reference.ref(), reference.version(), CONTENT_TYPE,
                content.getBytes(StandardCharsets.UTF_8)));
    }

    public static class DataTransformResolutionException extends RuntimeException {
        public DataTransformResolutionException(String message) {
            super(message);
        }

        public DataTransformResolutionException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
