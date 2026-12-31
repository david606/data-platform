package com.mtx.dataplatform.workerruntime.execution.ods;

import com.mtx.dataplatform.contracts.TaskExecutionRequestedPayload.ImmutableReference;
import com.mtx.dataplatform.workerruntime.execution.ExecutionRegistrationSnapshotLoader;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;

import java.time.Instant;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * {@link OdsRowInputResolver} 表白名单的最小单元测试。
 *
 * <p>只覆盖「声明的表才会读 Doris」：未声明或空白名单必须在 parse 阶段失败关闭，
 * 不得调用 {@link OdsRowReader}。</p>
 */
class OdsRowInputResolverTest {

    private static final String MEITUAN_REF =
            "ods-row://ods_meituan_order/task-1/attempt-1/1/1";
    private static final String DIGEST = "a".repeat(64);

    @Test
    void readsWhenMeituanTableIsDeclared() {
        OdsRowReader reader = mock(OdsRowReader.class);
        when(reader.readOne(any())).thenReturn(new OdsRowReader.ReadResult("{}", DIGEST));
        OdsRowInputResolver resolver = new OdsRowInputResolver(reader, Set.of("ods_meituan_order"));

        resolver.resolve(snapshot(MEITUAN_REF, DIGEST));

        verify(reader).readOne(any());
    }

    @Test
    void acceptsIdentityPinOfOdsRowRefForAutomaticDwdTrigger() {
        OdsRowReader reader = mock(OdsRowReader.class);
        when(reader.readOne(any())).thenReturn(new OdsRowReader.ReadResult("{}", DIGEST));
        OdsRowInputResolver resolver = new OdsRowInputResolver(reader, Set.of("ods_meituan_order"));

        resolver.resolve(snapshot(MEITUAN_REF, OdsRowReader.sha256(MEITUAN_REF)));

        verify(reader).readOne(any());
    }

    @Test
    void rejectsUndeclaredMeituanTableWithoutReading() {
        OdsRowReader reader = mock(OdsRowReader.class);
        OdsRowInputResolver resolver = new OdsRowInputResolver(
                reader, Set.of("ods_other_source_order"));

        assertThatThrownBy(() -> resolver.resolve(snapshot(MEITUAN_REF, DIGEST)))
                .isInstanceOf(OdsRowInputResolver.OdsRowResolutionException.class)
                .hasMessageContaining("ODS_ROW_INPUT_REFERENCE_UNSUPPORTED")
                .hasMessageContaining("TABLE_NOT_ALLOWED");

        verify(reader, never()).readOne(any());
    }

    @Test
    void failsClosedWhenReaderIsUnavailable() {
        ObjectProvider<OdsRowReader> missingReader = mock(ObjectProvider.class);
        when(missingReader.getIfAvailable()).thenReturn(null);
        OdsRowInputResolver resolver = new OdsRowInputResolver(
                missingReader, Set.of("ods_meituan_order"));

        assertThatThrownBy(() -> resolver.resolve(snapshot(MEITUAN_REF, DIGEST)))
                .isInstanceOf(OdsRowInputResolver.OdsRowResolutionException.class)
                .hasMessage("ODS_ROW_READER_UNAVAILABLE");
    }

    @Test
    void rejectsEmptyAllowListWithoutReading() {
        OdsRowReader reader = mock(OdsRowReader.class);
        OdsRowInputResolver resolver = new OdsRowInputResolver(reader, Set.of());

        assertThatThrownBy(() -> resolver.resolve(snapshot(MEITUAN_REF, DIGEST)))
                .isInstanceOf(OdsRowInputResolver.OdsRowResolutionException.class)
                .hasMessageContaining("ODS_ROW_INPUT_REFERENCE_UNSUPPORTED")
                .hasMessageContaining("TABLE_NOT_ALLOWED");

        verify(reader, never()).readOne(any());
    }

    private static ExecutionRegistrationSnapshotLoader.ExecutionSnapshot snapshot(
            String ref, String version) {
        return new ExecutionRegistrationSnapshotLoader.ExecutionSnapshot(
                1, "event-1", Instant.parse("2026-12-29T00:00:00Z"),
                "task-1", "attempt-1", 1, "MEITUAN_ORDER_DWD_TRANSFORM",
                "pipeline-1", "v1",
                List.of(new ImmutableReference(ref, version)),
                List.of());
    }
}
