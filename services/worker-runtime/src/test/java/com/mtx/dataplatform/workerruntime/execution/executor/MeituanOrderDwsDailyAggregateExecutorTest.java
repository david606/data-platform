package com.mtx.dataplatform.workerruntime.execution.executor;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.example.DwsMeituanOrderStatusDailyRow;
import com.mtx.dataplatform.contracts.window.DwsWindowReference;
import com.mtx.dataplatform.workerruntime.execution.ExecutionRegistrationSnapshotLoader;
import com.mtx.dataplatform.workerruntime.execution.dws.DwdOrderDailyAggregateSource;
import com.mtx.dataplatform.workerruntime.execution.dws.PublishedDwdOrderDailySource;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * {@link MeituanOrderDwsDailyAggregateExecutor} 的单元测试（E5-01-02 §8.1）。
 *
 * <p>覆盖：R8-a / R8-b 恒等式、<b>零行 → {@code MEITUAN_DWS_NO_PUBLISHED_DWD_ROWS_FOR_DATE}</b>、
 * 非法 {@code statDate} 返回 {@code failed} 而非抛异常、输出恰好一行、以及
 * 「全部计数列以 JSON 字符串输出」（E2-02-03 / E3-01 已两次踩过的缺陷）。</p>
 */
class MeituanOrderDwsDailyAggregateExecutorTest {

    private static final String STAT_DATE = "2026-12-23";

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void producesExactlyOneRowWithAllCountsAsJsonStrings() throws Exception {
        MeituanOrderDwsDailyAggregateExecutor executor = executorReturning(baseline());

        WorkerExecutionResult result = executor.execute(context(STAT_DATE));

        assertThat(result.outcome()).isEqualTo(WorkerExecutionResult.Outcome.SUCCEEDED);
        var root = mapper.readTree(result.outputContent());
        assertThat(root.get("output_type").asText())
                .isEqualTo(DwsMeituanOrderStatusDailyRow.OUTPUT_TYPE);
        var rows = root.get("rows");
        assertThat(rows).hasSize(1);
        var row = rows.get(0);

        // 13 个业务列，无多余无缺失。
        assertThat(row.size()).isEqualTo(13);
        // 关键回归点：所有数值列必须是 JSON 字符串，否则生产解析器判为字段缺失。
        for (String countColumn : List.of("dwd_row_count", "order_count_total",
                "order_count_accepted", "order_count_completed", "order_count_cancelled",
                "order_count_unverified", "order_count_unknown",
                "order_count_business_usable", "order_count_not_business_usable")) {
            assertThat(row.get(countColumn).isTextual())
                    .as("%s must be a JSON string", countColumn)
                    .isTrue();
        }
        assertThat(row.get("stat_date").asText()).isEqualTo(STAT_DATE);
        assertThat(row.get("aggregate_rule_version").asText())
                .isEqualTo("meituan-order-dws-daily/v1+Asia/Shanghai");
        assertThat(row.get("dwd_row_count").asText()).isEqualTo("5");
        assertThat(row.get("order_count_total").asText()).isEqualTo("2");
        assertThat(row.get("order_count_unverified").asText()).isEqualTo("1");
        assertThat(row.get("source_evidence_digest").asText())
                .isEqualTo("d6dac498b367b21f421bfc5df979cdbff2cbeef1b7a500af690cda0014214fdd");
    }

    @Test
    void zeroContributionRowsFailInsteadOfProducingAZeroRow() {
        // 零贡献行直接失败：平台无法区分「该日无订单」与「DWD 未就绪 / 日期传错」。
        MeituanOrderDwsDailyAggregateExecutor executor = executorReturning(null);

        WorkerExecutionResult result = executor.execute(context(STAT_DATE));

        assertThat(result.outcome()).isEqualTo(WorkerExecutionResult.Outcome.FAILED);
        assertThat(result.safeErrorCode()).isEqualTo("MEITUAN_DWS_NO_PUBLISHED_DWD_ROWS_FOR_DATE");
        assertThat(result.failureCategory()).isEqualTo("TRANSFORM_VALIDATION");
        assertThat(result.outputContent()).isNull();
    }

    @Test
    void illegalStatDateReturnsFailedInsteadOfThrowing() {
        MeituanOrderDwsDailyAggregateExecutor executor = executorReturning(baseline());

        // 窗口描述里的日期非法：Executor 契约要求返回 failed，不抛异常。
        WorkerExecutionResult result = executor.execute(contextWithWindowJson(
                "{\"windowType\":\"STAT_DATE\",\"statDate\":\"2026-02-30\"}"));

        assertThat(result.outcome()).isEqualTo(WorkerExecutionResult.Outcome.FAILED);
        assertThat(result.safeErrorCode()).isEqualTo("MEITUAN_DWS_STAT_DATE_INVALID");
    }

    @Test
    void rejectsWindowWithUnexpectedFieldCountOrType() {
        MeituanOrderDwsDailyAggregateExecutor executor = executorReturning(baseline());

        assertThat(executor.execute(contextWithWindowJson(
                "{\"windowType\":\"STAT_DATE\",\"statDate\":\"2026-12-23\",\"extra\":\"x\"}"))
                .safeErrorCode()).isEqualTo("MEITUAN_DWS_WINDOW_SCHEMA_INVALID");
        assertThat(executor.execute(contextWithWindowJson(
                "{\"windowType\":\"MONTH\",\"statDate\":\"2026-12-23\"}"))
                .safeErrorCode()).isEqualTo("MEITUAN_DWS_WINDOW_TYPE_UNSUPPORTED");
        assertThat(executor.execute(contextWithWindowJson(
                "{\"windowType\":\"STAT_DATE\"}"))
                .safeErrorCode()).isEqualTo("MEITUAN_DWS_WINDOW_SCHEMA_INVALID");
        assertThat(executor.execute(contextWithWindowJson("not-json"))
                .safeErrorCode()).isEqualTo("MEITUAN_DWS_INPUT_INVALID_JSON");
    }

    @Test
    void invariantViolationFailsInsteadOfWritingARow() {
        // 状态桶之和 ≠ total：必须失败，不写行。
        DwdOrderDailyAggregateSource.DailyAggregate broken =
                new DwdOrderDailyAggregateSource.DailyAggregate(
                        STAT_DATE, 5L, 2L, 2L, 0L, 0L, 1L, 0L, 1L, 1L,
                        "2026-12-23T05:17:06Z", "a".repeat(64));

        WorkerExecutionResult result = executorReturning(broken).execute(context(STAT_DATE));

        assertThat(result.outcome()).isEqualTo(WorkerExecutionResult.Outcome.FAILED);
        assertThat(result.safeErrorCode())
                .isEqualTo("DWS_MEITUAN_ORDER_STATUS_DAILY_STATUS_BUCKET_INVARIANT_VIOLATED");
    }

    @Test
    void businessUsableInvariantViolationFailsInsteadOfWritingARow() {
        DwdOrderDailyAggregateSource.DailyAggregate broken =
                new DwdOrderDailyAggregateSource.DailyAggregate(
                        STAT_DATE, 5L, 2L, 1L, 0L, 0L, 1L, 0L, 2L, 1L,
                        "2026-12-23T05:17:06Z", "a".repeat(64));

        WorkerExecutionResult result = executorReturning(broken).execute(context(STAT_DATE));

        assertThat(result.outcome()).isEqualTo(WorkerExecutionResult.Outcome.FAILED);
        assertThat(result.safeErrorCode())
                .isEqualTo("DWS_MEITUAN_ORDER_STATUS_DAILY_BUSINESS_USABLE_INVARIANT_VIOLATED");
    }

    @Test
    void rejectsWrongTaskType() {
        MeituanOrderDwsDailyAggregateExecutor executor = executorReturning(baseline());
        ExecutionRegistrationSnapshotLoader.ExecutionSnapshot wrongType =
                new ExecutionRegistrationSnapshotLoader.ExecutionSnapshot(
                        1, "event-1", Instant.parse("2026-12-23T00:00:00Z"),
                        "task-1", "attempt-1", 1, "MEITUAN_ORDER_DWD_TRANSFORM",
                        "pipeline-1", "v1", inputRefs(), List.of());

        assertThatThrownBy(() -> executor.execute(new WorkerExecutionContext(wrongType, inputs())))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("MEITUAN_DWS_EXECUTOR_TASK_TYPE_MISMATCH");
    }

    @Test
    void rejectsWrongInputCountAndContentType() {
        MeituanOrderDwsDailyAggregateExecutor executor = executorReturning(baseline());

        assertThat(executor.execute(new WorkerExecutionContext(snapshot(STAT_DATE), List.of()))
                .safeErrorCode()).isEqualTo("MEITUAN_DWS_INPUT_REFERENCE_COUNT_INVALID");

        ResolvedExecutionInput wrongType = new ResolvedExecutionInput(
                DwsWindowReference.format(STAT_DATE), DwsWindowReference.version(STAT_DATE),
                "text/plain", DwsWindowReference.canonicalWindowJson(STAT_DATE).getBytes(StandardCharsets.UTF_8));
        assertThat(executor.execute(new WorkerExecutionContext(snapshot(STAT_DATE), List.of(wrongType)))
                .safeErrorCode()).isEqualTo("MEITUAN_DWS_INPUT_UNSUPPORTED_CONTENT_TYPE");
    }

    @Test
    void publishedInputFailureIsDistinctFromEmptyDay() {
        PublishedDwdOrderDailySource source = mock(PublishedDwdOrderDailySource.class);
        when(source.aggregate(anyString())).thenThrow(
                new PublishedDwdOrderDailySource.DwdPublishedInputException(
                        "MEITUAN_DWS_DWD_DWD_CONTENT_DIGEST_MISMATCH", new RuntimeException("mismatch")));
        MeituanOrderDwsDailyAggregateExecutor executor =
                new MeituanOrderDwsDailyAggregateExecutor(mapper, source);

        WorkerExecutionResult result = executor.execute(context(STAT_DATE));

        // 「已发布输入不可用」与「该日无数据」是两件不同的事，错误码必须可区分。
        assertThat(result.outcome()).isEqualTo(WorkerExecutionResult.Outcome.FAILED);
        assertThat(result.safeErrorCode()).isEqualTo("MEITUAN_DWS_DWD_DWD_CONTENT_DIGEST_MISMATCH");
    }

    @Test
    void contradictoryPublishedInputFailsClosed() {
        PublishedDwdOrderDailySource source = mock(PublishedDwdOrderDailySource.class);
        when(source.aggregate(anyString())).thenThrow(
                new PublishedDwdOrderDailySource.InconsistentDwdInputException(
                        "MEITUAN_DWS_DWD_INPUT_INCONSISTENT", STAT_DATE, "ORDER-1",
                        "2026-12-23T05:17:06Z"));
        MeituanOrderDwsDailyAggregateExecutor executor =
                new MeituanOrderDwsDailyAggregateExecutor(mapper, source);

        WorkerExecutionResult result = executor.execute(context(STAT_DATE));

        assertThat(result.outcome()).isEqualTo(WorkerExecutionResult.Outcome.FAILED);
        assertThat(result.safeErrorCode()).isEqualTo("MEITUAN_DWS_DWD_INPUT_INCONSISTENT");
    }

    @Test
    void timestampFormatViolationFailsClosed() {
        PublishedDwdOrderDailySource source = mock(PublishedDwdOrderDailySource.class);
        when(source.aggregate(anyString())).thenThrow(new IllegalArgumentException(
                "MEITUAN_DWS_TIMESTAMP_FORMAT_UNSUPPORTED:2026-12-23T05:17:06.500Z"));
        MeituanOrderDwsDailyAggregateExecutor executor =
                new MeituanOrderDwsDailyAggregateExecutor(mapper, source);

        WorkerExecutionResult result = executor.execute(context(STAT_DATE));

        assertThat(result.outcome()).isEqualTo(WorkerExecutionResult.Outcome.FAILED);
        assertThat(result.safeErrorCode())
                .isEqualTo("MEITUAN_DWS_TIMESTAMP_FORMAT_UNSUPPORTED_2026-12-23T05_17_06.500Z");
    }

    private MeituanOrderDwsDailyAggregateExecutor executorReturning(
            DwdOrderDailyAggregateSource.DailyAggregate aggregate) {
        PublishedDwdOrderDailySource source = mock(PublishedDwdOrderDailySource.class);
        when(source.aggregate(anyString())).thenReturn(Optional.ofNullable(aggregate));
        return new MeituanOrderDwsDailyAggregateExecutor(mapper, source);
    }

    private static DwdOrderDailyAggregateSource.DailyAggregate baseline() {
        return new DwdOrderDailyAggregateSource.DailyAggregate(
                STAT_DATE,
                5L, 2L, 1L, 0L, 0L, 1L, 0L, 1L, 1L,
                "2026-12-23T05:17:06Z",
                "d6dac498b367b21f421bfc5df979cdbff2cbeef1b7a500af690cda0014214fdd");
    }

    private static WorkerExecutionContext context(String statDate) {
        return new WorkerExecutionContext(snapshot(statDate), inputs());
    }

    private static WorkerExecutionContext contextWithWindowJson(String windowJson) {
        return new WorkerExecutionContext(snapshot(STAT_DATE), List.of(new ResolvedExecutionInput(
                DwsWindowReference.format(STAT_DATE), DwsWindowReference.version(STAT_DATE),
                "application/json", windowJson.getBytes(StandardCharsets.UTF_8))));
    }

    private static List<ResolvedExecutionInput> inputs() {
        return List.of(new ResolvedExecutionInput(
                DwsWindowReference.format(STAT_DATE), DwsWindowReference.version(STAT_DATE),
                "application/json",
                DwsWindowReference.canonicalWindowJson(STAT_DATE).getBytes(StandardCharsets.UTF_8)));
    }

    private static List<com.mtx.dataplatform.contracts.TaskExecutionRequestedPayload.ImmutableReference>
            inputRefs() {
        return List.of(new com.mtx.dataplatform.contracts.TaskExecutionRequestedPayload
                .ImmutableReference(DwsWindowReference.format(STAT_DATE),
                        DwsWindowReference.version(STAT_DATE)));
    }

    private static ExecutionRegistrationSnapshotLoader.ExecutionSnapshot snapshot(String statDate) {
        return new ExecutionRegistrationSnapshotLoader.ExecutionSnapshot(
                1, "event-1", Instant.parse("2026-12-23T00:00:00Z"),
                "task-1", "attempt-1", 1, MeituanOrderDwsDailyAggregateExecutor.TASK_TYPE,
                "pipeline-1", "v1",
                List.of(new com.mtx.dataplatform.contracts.TaskExecutionRequestedPayload
                        .ImmutableReference(DwsWindowReference.format(statDate),
                                DwsWindowReference.version(statDate))),
                List.of());
    }
}
