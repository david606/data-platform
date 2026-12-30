package com.mtx.dataplatform.workerruntime.execution.transform;

import com.mtx.dataplatform.contracts.TaskExecutionRequestedPayload.ImmutableReference;
import com.mtx.dataplatform.contracts.transform.DataTransformReference;
import com.mtx.dataplatform.workerruntime.execution.ExecutionRegistrationSnapshotLoader.ExecutionSnapshot;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DataTransformInputResolverTest {

    private final DataTransformInputResolver resolver = new DataTransformInputResolver();

    @Test
    void materializesCanonicalCommandJson() {
        String orderId = "8097180360010136914";
        String transformId = "taobao-shangou-order-header";
        ExecutionSnapshot snapshot = snapshot(
                DataTransformReference.format(transformId, orderId),
                DataTransformReference.version(transformId, orderId));
        var inputs = resolver.resolve(snapshot);
        assertThat(inputs).hasSize(1);
        assertThat(new String(inputs.getFirst().content(), StandardCharsets.UTF_8))
                .isEqualTo(DataTransformReference.canonicalCommandJson(transformId, orderId));
    }

    @Test
    void rejectsDigestMismatch() {
        ExecutionSnapshot snapshot = snapshot(
                DataTransformReference.format("taobao-shangou-order-header", "ORDER-1"),
                "0".repeat(64));
        assertThatThrownBy(() -> resolver.resolve(snapshot))
                .isInstanceOf(DataTransformInputResolver.DataTransformResolutionException.class)
                .hasMessageContaining("DATA_TRANSFORM_CONTENT_DIGEST_MISMATCH");
    }

    private static ExecutionSnapshot snapshot(String ref, String version) {
        return new ExecutionSnapshot(
                1, "event-1", Instant.parse("2026-12-30T00:00:00Z"),
                "task-1", "attempt-1", 1L, "DATA_TRANSFORM",
                "pipeline-1", "v1",
                List.of(new ImmutableReference(ref, version)),
                List.of());
    }
}
