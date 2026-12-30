package com.mtx.dataplatform.workerruntime.execution.transform;

import com.mtx.dataplatform.workerruntime.execution.executor.WorkerExecutionResult;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DataTransformRegistryTest {

    @Test
    void resolvesHandlerByExactTransformId() {
        DataTransformHandler handler = new StubHandler("fuiou-dine-in-candidate-order-type-01");
        DataTransformRegistry registry = new DataTransformRegistry(List.of(handler));

        assertThat(registry.resolve("fuiou-dine-in-candidate-order-type-01")).isSameAs(handler);
        assertThat(registry.transformIds()).containsExactly("fuiou-dine-in-candidate-order-type-01");
        assertThat(registry.resolve("taobao-shangou-order-header")).isNull();
        assertThat(registry.resolve(null)).isNull();
    }

    @Test
    void allowsEmptyRegistry() {
        DataTransformRegistry registry = new DataTransformRegistry(List.of());

        assertThat(registry.transformIds()).isEmpty();
        assertThat(registry.resolve("taobao-shangou-order-header")).isNull();
    }

    @Test
    void rejectsDuplicateTransformIdAtStartup() {
        assertThatThrownBy(() -> new DataTransformRegistry(List.of(
                new StubHandler("taobao-shangou-order-header"),
                new StubHandler("taobao-shangou-order-header"))))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("DUPLICATE_DATA_TRANSFORM_ID:taobao-shangou-order-header");
    }

    @Test
    void rejectsInvalidTransformIdAtStartup() {
        assertThatThrownBy(() -> new DataTransformRegistry(List.of(new StubHandler("TAOBAO"))))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("INVALID_DATA_TRANSFORM_ID");
        assertThatThrownBy(() -> new DataTransformRegistry(List.of(new StubHandler(null))))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("INVALID_DATA_TRANSFORM_ID");
    }

    private record StubHandler(String transformId) implements DataTransformHandler {
        @Override
        public WorkerExecutionResult transform(String orderId) {
            throw new UnsupportedOperationException("not used");
        }
    }
}
