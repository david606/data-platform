package com.mtx.dataplatform.workerruntime.execution.output;

import com.mtx.dataplatform.contracts.CanonicalRow;
import com.mtx.dataplatform.contracts.ClaimOutputSchema;
import com.mtx.dataplatform.workerruntime.execution.ClaimOutputTypeWriter;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 验证输出类型注册表的解析与失败关闭语义。
 *
 * <p>本类不连接 Doris，也不构造真实 Writer：注册表只依赖
 * {@link ClaimOutputTypeWriter#schema()} 与标识，因此可以用最小替身精确验证冲突检测。</p>
 */
class WorkerOutputTypeRegistryTest {

    @Test
    void shouldResolveRegisteredOutputType() {
        StubWriter writer = new StubWriter("SAMPLE_V1", "doris-sample-v1");
        WorkerOutputTypeRegistry registry = new WorkerOutputTypeRegistry(List.of(writer));

        assertThat(registry.resolve("SAMPLE_V1")).isSameAs(writer);
        assertThat(registry.supports("SAMPLE_V1")).isTrue();
        assertThat(registry.supports("UNKNOWN_V1")).isFalse();
        assertThat(registry.outputTypes()).containsExactly("SAMPLE_V1");
    }

    @Test
    void shouldRejectUnknownOutputTypeInsteadOfFallingBack() {
        WorkerOutputTypeRegistry registry = new WorkerOutputTypeRegistry(List.of(
                new StubWriter("SAMPLE_V1", "doris-sample-v1")));

        assertThatThrownBy(() -> registry.resolve("UNKNOWN_V1"))
                .isInstanceOf(WorkerOutputTypeRegistry.UnsupportedOutputTypeException.class)
                .hasMessage("UNSUPPORTED_WORKER_OUTPUT_TYPE:UNKNOWN_V1");
    }

    @Test
    void shouldRejectBlankOutputType() {
        WorkerOutputTypeRegistry registry = new WorkerOutputTypeRegistry(List.of());

        assertThatThrownBy(() -> registry.resolve(null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("WORKER_OUTPUT_TYPE_REQUIRED");
        assertThatThrownBy(() -> registry.resolve(" "))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("WORKER_OUTPUT_TYPE_REQUIRED");
    }

    @Test
    void shouldRejectDuplicateOutputTypeAtStartup() {
        assertThatThrownBy(() -> new WorkerOutputTypeRegistry(List.of(
                new StubWriter("SAMPLE_V1", "doris-sample-a"),
                new StubWriter("SAMPLE_V1", "doris-sample-b"))))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("DUPLICATE_WORKER_OUTPUT_TYPE:SAMPLE_V1");
    }

    @Test
    void shouldRejectTwoOutputTypesSharingOneStorageProfile() {
        // Manifest 只携带 Storage Profile；共用 Profile 会让 Reader 无法区分物理表。
        assertThatThrownBy(() -> new WorkerOutputTypeRegistry(List.of(
                new StubWriter("SAMPLE_A_V1", "doris-shared-v1"),
                new StubWriter("SAMPLE_B_V1", "doris-shared-v1"))))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("DUPLICATE_WORKER_OUTPUT_STORAGE_PROFILE:doris-shared-v1");
    }

    @Test
    void shouldAllowEmptyRegistryBecauseLegacyOutputDoesNotNeedTypedWriters() {
        WorkerOutputTypeRegistry registry = new WorkerOutputTypeRegistry(List.of());

        assertThat(registry.outputTypes()).isEmpty();
        assertThat(registry.supports(null)).isFalse();
    }

    @Test
    void shouldReadOutputTypeFromContentOrReturnNullForLegacyOutput() {
        com.fasterxml.jackson.databind.ObjectMapper mapper = new com.fasterxml.jackson.databind.ObjectMapper();

        assertThat(ClaimOutputTypeWriter.outputTypeOf(mapper,
                "{\"output_type\":\"SAMPLE_V1\",\"rows\":[]}")).isEqualTo("SAMPLE_V1");
        assertThat(ClaimOutputTypeWriter.outputTypeOf(mapper,
                "{\"rows\":[{\"order_id\":\"LEGACY\"}]}")).isNull();
        assertThat(ClaimOutputTypeWriter.outputTypeOf(mapper, "not-json")).isNull();
        assertThat(ClaimOutputTypeWriter.outputTypeOf(mapper, "{\"output_type\":42}")).isNull();
    }

    /** 只声明类型与 Profile 的最小替身；读写方法在注册表测试中不会被调用。 */
    private record StubWriter(String outputType, String storageProfileId) implements ClaimOutputTypeWriter {

        @Override
        public ClaimOutputSchema schema() {
            return new ClaimOutputSchema(
                    outputType,
                    "sample_poc",
                    "sample-poc",
                    storageProfileId,
                    "sample_poc/v1\ntask_id|VARCHAR(128)|NOT_NULL|KEY",
                    List.of(new ClaimOutputSchema.Column("task_id", "VARCHAR(128)", true, false)));
        }

        @Override
        public CanonicalRow parse(String outputContent, ClaimIdentity claimIdentity) {
            throw new UnsupportedOperationException("not used");
        }

        @Override
        public ReadResult read(ClaimIdentity claimIdentity) {
            throw new UnsupportedOperationException("not used");
        }

        @Override
        public void insert(CanonicalRow row) {
            throw new UnsupportedOperationException("not used");
        }

        @Override
        public String physicalLocator(ClaimIdentity claimIdentity) {
            throw new UnsupportedOperationException("not used");
        }
    }
}
