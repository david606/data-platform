package com.mtx.dataplatform.workerruntime.execution.dws;

import com.mtx.dataplatform.contracts.TaskExecutionRequestedPayload.ImmutableReference;
import com.mtx.dataplatform.contracts.window.DwsWindowReference;
import com.mtx.dataplatform.workerruntime.execution.ExecutionRegistrationSnapshotLoader;
import com.mtx.dataplatform.workerruntime.execution.executor.ResolvedExecutionInput;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * {@link DwsWindowInputResolver} 的单元测试（E5-01-02 §8.1）。
 *
 * <p>覆盖：ref 数量 ≠1、摘要不匹配、成功返回恰好 1 条且 {@code contentType=application/json}、
 * 以及「业务无关」——返回内容只有 {@code windowType} 与 {@code statDate}，不含规则版本或表名。</p>
 */
class DwsWindowInputResolverTest {

    private static final String STAT_DATE = "2026-12-23";
    private static final String VERSION = DwsWindowReference.version(STAT_DATE);

    private final DwsWindowInputResolver resolver = new DwsWindowInputResolver();

    @Test
    void resolvesExactlyOneJsonInputWithWindowDescription() {
        List<ResolvedExecutionInput> inputs = resolver.resolve(
                snapshot(List.of(new ImmutableReference(DwsWindowReference.format(STAT_DATE), VERSION))));

        assertThat(inputs).hasSize(1);
        ResolvedExecutionInput input = inputs.getFirst();
        assertThat(input.contentType()).isEqualTo("application/json");
        assertThat(input.ref()).isEqualTo("dws-window://2026-12-23");
        assertThat(input.version()).isEqualTo(VERSION);
        String content = new String(input.content(), StandardCharsets.UTF_8);
        // 平台解析器保持业务无关：只有 windowType 与 statDate，没有表名、没有规则版本。
        assertThat(content).isEqualTo("{\"windowType\":\"STAT_DATE\",\"statDate\":\"2026-12-23\"}");
        assertThat(content).doesNotContain("meituan");
        assertThat(content).doesNotContain("aggregate");
        assertThat(content).doesNotContain("dwd_meituan_order");
    }

    @Test
    void rejectsInputReferenceCountOtherThanOne() {
        assertThatThrownBy(() -> resolver.resolve(snapshot(List.of())))
                .isInstanceOf(DwsWindowInputResolver.DwsWindowResolutionException.class)
                .hasMessageContaining("DWS_WINDOW_INPUT_REFERENCE_COUNT_INVALID");

        assertThatThrownBy(() -> resolver.resolve(snapshot(List.of(
                new ImmutableReference(DwsWindowReference.format(STAT_DATE), VERSION),
                new ImmutableReference(DwsWindowReference.format("2026-12-24"),
                        DwsWindowReference.version("2026-12-24"))))))
                .isInstanceOf(DwsWindowInputResolver.DwsWindowResolutionException.class)
                .hasMessageContaining("DWS_WINDOW_INPUT_REFERENCE_COUNT_INVALID");
    }

    @Test
    void rejectsDigestMismatchAndDoesNotReturnContent() {
        // 摘要不匹配必须 fail-closed，且不返回内容：下游不得基于不可信窗口做聚合。
        assertThatThrownBy(() -> resolver.resolve(snapshot(List.of(
                new ImmutableReference(DwsWindowReference.format(STAT_DATE), "0".repeat(64))))))
                .isInstanceOf(DwsWindowInputResolver.DwsWindowResolutionException.class)
                .hasMessageContaining("DWS_WINDOW_CONTENT_DIGEST_MISMATCH");
    }

    @Test
    void rejectsUnsupportedReference() {
        assertThatThrownBy(() -> resolver.resolve(snapshot(List.of(
                new ImmutableReference("dws-window://2026-02-30", VERSION)))))
                .isInstanceOf(DwsWindowInputResolver.DwsWindowResolutionException.class)
                .hasMessageContaining("DWS_WINDOW_INPUT_REFERENCE_UNSUPPORTED");
    }

    @Test
    void supportsOnlyDwsWindowScheme() {
        assertThat(DwsWindowInputResolver.supports("dws-window://2026-12-23")).isTrue();
        assertThat(DwsWindowInputResolver.supports("ods-row://ods_meituan_order/t/a/1/1")).isFalse();
        assertThat(DwsWindowInputResolver.supports("ingestion-record/x/raw-payload")).isFalse();
        assertThat(DwsWindowInputResolver.supports(null)).isFalse();
    }

    private static ExecutionRegistrationSnapshotLoader.ExecutionSnapshot snapshot(
            List<ImmutableReference> inputRefs) {
        return new ExecutionRegistrationSnapshotLoader.ExecutionSnapshot(
                1, "event-1", Instant.parse("2026-12-23T00:00:00Z"),
                "task-1", "attempt-1", 1, "MEITUAN_ORDER_DWS_DAILY_AGGREGATE",
                "pipeline-1", "v1", inputRefs, List.of());
    }
}
