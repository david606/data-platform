package com.mtx.dataplatform.workerruntime.execution.executor;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.example.AdsMeituanOrderDailyMetricRow;
import com.mtx.dataplatform.contracts.window.DwsWindowReference;
import com.mtx.dataplatform.workerruntime.execution.ClaimOutputTypeWriter.ClaimIdentity;
import com.mtx.dataplatform.workerruntime.execution.ExecutionRegistrationSnapshotLoader;
import com.mtx.dataplatform.workerruntime.execution.ads.AdsPublishedDwsOrderDailySource;
import com.mtx.dataplatform.workerruntime.execution.output.AdsMeituanOrderDailyMetricOutputTypeWriter;
import com.mtx.dataplatform.workerruntime.execution.output.DorisAdsMeituanOrderDailyMetricWriter;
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
 * {@link MeituanOrderAdsDailyMetricExecutor} 的单元测试。
 *
 * <p>覆盖任务要求的 4 个核心场景：</p>
 * <ol>
 *   <li>正常输入生成一条 ADS 输出；</li>
 *   <li>同一日期多条 DWS 记录业务值一致 → 收敛为一条并记录来源行数；</li>
 *   <li>同一日期业务值不一致 → 任务失败且不写 ADS；</li>
 *   <li>没有可用输入 → 任务失败且不写 ADS。</li>
 * </ol>
 * <p>另含「真实输出字节喂给生产解析器」的契约断言（E2-02-03 / E3-01 已两次踩过的同类缺陷）。</p>
 */
class MeituanOrderAdsDailyMetricExecutorTest {

    private static final String STAT_DATE = "2026-12-23";
    private static final String EVIDENCE_DIGEST =
            "d6dac498b367b21f421bfc5df979cdbff2cbeef1b7a500af690cda0014214fdd";
    private static final ClaimIdentity IDENTITY =
            new ClaimIdentity("task-ads-1", "attempt-ads-1", 1L, 1L);

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void producesExactlyOneRowWithAllCountsAsJsonStrings() throws Exception {
        MeituanOrderAdsDailyMetricExecutor executor = executorReturning(baseline(1));

        WorkerExecutionResult result = executor.execute(context(STAT_DATE));

        assertThat(result.outcome()).isEqualTo(WorkerExecutionResult.Outcome.SUCCEEDED);
        var root = mapper.readTree(result.outputContent());
        assertThat(root.get("output_type").asText())
                .isEqualTo(AdsMeituanOrderDailyMetricRow.OUTPUT_TYPE);
        var rows = root.get("rows");
        assertThat(rows).hasSize(1);
        var row = rows.get(0);

        // 9 个业务列，无多余无缺失。
        assertThat(row.size()).isEqualTo(9);
        // 关键回归点：所有数值列必须是 JSON 字符串，否则生产解析器判为字段缺失。
        for (String countColumn : List.of("order_count_total", "order_count_business_usable",
                "order_count_not_business_usable", "source_dws_row_count")) {
            assertThat(row.get(countColumn).isTextual())
                    .as("%s must be a JSON string", countColumn)
                    .isTrue();
        }
        assertThat(row.get("stat_date").asText()).isEqualTo(STAT_DATE);
        assertThat(row.get("metric_rule_version").asText())
                .isEqualTo("meituan-order-ads-daily-metric/v1+Asia/Shanghai");
        assertThat(row.get("order_count_total").asText()).isEqualTo("2");
        assertThat(row.get("source_dataset_id").asText())
                .isEqualTo("dataset.example.dws-meituan-order-status-daily");
        assertThat(row.get("source_aggregate_rule_version").asText())
                .isEqualTo("meituan-order-dws-daily/v1+Asia/Shanghai");
        assertThat(row.get("source_dws_evidence_digest").asText()).isEqualTo(EVIDENCE_DIGEST);
    }

    @Test
    void consistentMultipleDwsRowsConvergeToOneRowAndRecordSourceRowCount() throws Exception {
        // 同一日期 3 条已发布 DWS 记录，业务值完全一致 → 收敛为一条，来源行数=3。
        MeituanOrderAdsDailyMetricExecutor executor = executorReturning(baseline(3));

        WorkerExecutionResult result = executor.execute(context(STAT_DATE));

        assertThat(result.outcome()).isEqualTo(WorkerExecutionResult.Outcome.SUCCEEDED);
        var row = mapper.readTree(result.outputContent()).get("rows").get(0);
        assertThat(row.get("source_dws_row_count").asText()).isEqualTo("3");
        // 收敛不改变业务值：仍是同一组计数。
        assertThat(row.get("order_count_total").asText()).isEqualTo("2");
        assertThat(row.get("order_count_business_usable").asText()).isEqualTo("1");
    }

    @Test
    void inconsistentDwsValuesFailWithoutWritingAnAdsRow() {
        // 同一日期业务值不一致：必须失败，不猜测最新记录，不写 ADS 行。
        AdsPublishedDwsOrderDailySource source = mock(AdsPublishedDwsOrderDailySource.class);
        when(source.readDailyMetric(anyString())).thenThrow(
                new AdsPublishedDwsOrderDailySource.InconsistentDwsInputException(
                        "ADS_DWS_SOURCE_INCONSISTENT_DAILY_VALUES", STAT_DATE, 2));
        MeituanOrderAdsDailyMetricExecutor executor =
                new MeituanOrderAdsDailyMetricExecutor(mapper, source);

        WorkerExecutionResult result = executor.execute(context(STAT_DATE));

        assertThat(result.outcome()).isEqualTo(WorkerExecutionResult.Outcome.FAILED);
        assertThat(result.safeErrorCode()).isEqualTo("MEITUAN_ADS_DWS_INPUT_INCONSISTENT");
        assertThat(result.failureCategory()).isEqualTo("TRANSFORM_VALIDATION");
        assertThat(result.outputContent()).isNull();
    }

    @Test
    void noPublishedInputFailsInsteadOfProducingAZeroRow() {
        // 没有可用输入 → 任务失败，不写 ADS 行，绝不产出 order_count_total=0。
        MeituanOrderAdsDailyMetricExecutor executor = executorReturning(null);

        WorkerExecutionResult result = executor.execute(context(STAT_DATE));

        assertThat(result.outcome()).isEqualTo(WorkerExecutionResult.Outcome.FAILED);
        assertThat(result.safeErrorCode()).isEqualTo("MEITUAN_ADS_NO_PUBLISHED_DWS_INPUT");
        assertThat(result.failureCategory()).isEqualTo("TRANSFORM_VALIDATION");
        assertThat(result.outputContent()).isNull();
    }

    @Test
    void unpublishedSourceAndDigestMismatchAreDistinctFromEmptyDay() {
        AdsPublishedDwsOrderDailySource source = mock(AdsPublishedDwsOrderDailySource.class);
        when(source.readDailyMetric(anyString())).thenThrow(
                new AdsPublishedDwsOrderDailySource.DwsPublishedInputException(
                        "ADS_DWS_SOURCE_NOT_PUBLISHED"));
        MeituanOrderAdsDailyMetricExecutor executor =
                new MeituanOrderAdsDailyMetricExecutor(mapper, source);

        // 「DWS 尚未发布」与「该日无数据」是两件不同的事，错误码必须可区分。
        assertThat(executor.execute(context(STAT_DATE)).safeErrorCode())
                .isEqualTo("ADS_DWS_SOURCE_NOT_PUBLISHED");

        AdsPublishedDwsOrderDailySource tampered = mock(AdsPublishedDwsOrderDailySource.class);
        when(tampered.readDailyMetric(anyString())).thenThrow(
                new AdsPublishedDwsOrderDailySource.DwsPublishedInputException(
                        "ADS_DWS_SOURCE_CONTENT_DIGEST_MISMATCH"));
        assertThat(new MeituanOrderAdsDailyMetricExecutor(mapper, tampered)
                .execute(context(STAT_DATE)).safeErrorCode())
                .isEqualTo("ADS_DWS_SOURCE_CONTENT_DIGEST_MISMATCH");
    }

    @Test
    void illegalStatDateReturnsFailedInsteadOfThrowing() {
        MeituanOrderAdsDailyMetricExecutor executor = executorReturning(baseline(1));

        WorkerExecutionResult result = executor.execute(contextWithWindowJson(
                "{\"windowType\":\"STAT_DATE\",\"statDate\":\"2026-02-30\"}"));

        assertThat(result.outcome()).isEqualTo(WorkerExecutionResult.Outcome.FAILED);
        assertThat(result.safeErrorCode()).isEqualTo("MEITUAN_ADS_STAT_DATE_INVALID");
    }

    @Test
    void rejectsWindowWithUnexpectedFieldCountOrType() {
        MeituanOrderAdsDailyMetricExecutor executor = executorReturning(baseline(1));

        assertThat(executor.execute(contextWithWindowJson(
                "{\"windowType\":\"STAT_DATE\",\"statDate\":\"2026-12-23\",\"extra\":\"x\"}"))
                .safeErrorCode()).isEqualTo("MEITUAN_ADS_WINDOW_SCHEMA_INVALID");
        assertThat(executor.execute(contextWithWindowJson(
                "{\"windowType\":\"MONTH\",\"statDate\":\"2026-12-23\"}"))
                .safeErrorCode()).isEqualTo("MEITUAN_ADS_WINDOW_TYPE_UNSUPPORTED");
        assertThat(executor.execute(contextWithWindowJson(
                "{\"windowType\":\"STAT_DATE\"}"))
                .safeErrorCode()).isEqualTo("MEITUAN_ADS_WINDOW_SCHEMA_INVALID");
        assertThat(executor.execute(contextWithWindowJson("not-json"))
                .safeErrorCode()).isEqualTo("MEITUAN_ADS_INPUT_INVALID_JSON");
    }

    @Test
    void invariantViolationFailsInsteadOfWritingARow() {
        // 可用性之和 ≠ total：必须失败，不写行。
        AdsPublishedDwsOrderDailySource.ConsistentDailyMetric broken =
                new AdsPublishedDwsOrderDailySource.ConsistentDailyMetric(
                        STAT_DATE, 2L, 2L, 1L, 1L,
                        AdsMeituanOrderDailyMetricRow.SOURCE_DATASET_ID,
                        "meituan-order-dws-daily/v1+Asia/Shanghai", EVIDENCE_DIGEST,
                        List.of("t1|a1|1|1"));
        MeituanOrderAdsDailyMetricExecutor executor = executorReturning(broken);

        WorkerExecutionResult result = executor.execute(context(STAT_DATE));

        assertThat(result.outcome()).isEqualTo(WorkerExecutionResult.Outcome.FAILED);
        assertThat(result.safeErrorCode())
                .isEqualTo("ADS_MEITUAN_ORDER_DAILY_METRIC_BUSINESS_USABLE_INVARIANT_VIOLATED");
    }

    @Test
    void rejectsWrongTaskType() {
        MeituanOrderAdsDailyMetricExecutor executor = executorReturning(baseline(1));
        ExecutionRegistrationSnapshotLoader.ExecutionSnapshot wrongType =
                new ExecutionRegistrationSnapshotLoader.ExecutionSnapshot(
                        1, "event-1", Instant.parse("2026-12-23T00:00:00Z"),
                        "task-ads-1", "attempt-ads-1", 1,
                        "MEITUAN_ORDER_DWS_DAILY_AGGREGATE",
                        "pipeline-1", "v1", inputRefs(), List.of());

        assertThatThrownBy(() -> executor.execute(new WorkerExecutionContext(wrongType, inputs())))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("MEITUAN_ADS_EXECUTOR_TASK_TYPE_MISMATCH");
    }

    @Test
    void rejectsWrongInputCountAndContentType() {
        MeituanOrderAdsDailyMetricExecutor executor = executorReturning(baseline(1));

        assertThat(executor.execute(new WorkerExecutionContext(snapshot(STAT_DATE), List.of()))
                .safeErrorCode()).isEqualTo("MEITUAN_ADS_INPUT_REFERENCE_COUNT_INVALID");

        ResolvedExecutionInput wrongType = new ResolvedExecutionInput(
                DwsWindowReference.format(STAT_DATE), DwsWindowReference.version(STAT_DATE),
                "text/plain",
                DwsWindowReference.canonicalWindowJson(STAT_DATE).getBytes(StandardCharsets.UTF_8));
        assertThat(executor.execute(new WorkerExecutionContext(snapshot(STAT_DATE), List.of(wrongType)))
                .safeErrorCode()).isEqualTo("MEITUAN_ADS_INPUT_UNSUPPORTED_CONTENT_TYPE");
    }

    /**
     * 契约测试：把 Executor 的<b>真实输出字节</b>直接喂给生产解析器。
     *
     * <p>不可省略：E2-02-03（{@code item_count}）与 E3-01 已两次出现
     * 「Executor 输出与生产解析器不一致」的缺陷 —— Executor 把数值列序列化为 JSON 数字，
     * 而 {@code ClaimOutputContentParser} 只接受 {@code isTextual()}，导致写入期才失败。
     * 单元测试若各自 mock 对方，就永远抓不到这类缺陷。</p>
     */
    @Test
    void executorOutputIsAcceptedByProductionParserAndClaimIdentityIsInjected() {
        AdsPublishedDwsOrderDailySource.ConsistentDailyMetric metric = baseline(2);
        WorkerExecutionResult result = executorReturning(metric).execute(context(STAT_DATE));
        assertThat(result.outcome()).isEqualTo(WorkerExecutionResult.Outcome.SUCCEEDED);

        AdsMeituanOrderDailyMetricOutputTypeWriter writer =
                new AdsMeituanOrderDailyMetricOutputTypeWriter(
                        mock(DorisAdsMeituanOrderDailyMetricWriter.class), mapper);
        AdsMeituanOrderDailyMetricRow row = (AdsMeituanOrderDailyMetricRow)
                writer.parse(result.outputContent(), IDENTITY);

        // 逐字段相等：解析结果必须与收敛结果一致，不得有任何静默转换。
        assertThat(row.statDate()).isEqualTo(metric.statDate());
        assertThat(row.metricRuleVersion())
                .isEqualTo(AdsMeituanOrderDailyMetricRow.METRIC_RULE_VERSION);
        assertThat(row.orderCountTotal()).isEqualTo(metric.orderCountTotal());
        assertThat(row.orderCountBusinessUsable()).isEqualTo(metric.orderCountBusinessUsable());
        assertThat(row.orderCountNotBusinessUsable()).isEqualTo(metric.orderCountNotBusinessUsable());
        assertThat(row.sourceDwsRowCount()).isEqualTo(metric.sourceDwsRowCount());
        assertThat(row.sourceDatasetId()).isEqualTo(metric.sourceDatasetId());
        assertThat(row.sourceAggregateRuleVersion()).isEqualTo(metric.sourceAggregateRuleVersion());
        assertThat(row.sourceDwsEvidenceDigest()).isEqualTo(metric.sourceDwsEvidenceDigest());
        // 身份由 ClaimIdentity 注入，Executor 未参与。
        assertThat(row.taskId()).isEqualTo("task-ads-1");
        assertThat(row.attemptId()).isEqualTo("attempt-ads-1");
        assertThat(row.fencingToken()).isEqualTo(1L);
        assertThat(row.claimGeneration()).isEqualTo(1L);
        // 恒等式在解析期即校验。
        row.requireInvariants();
    }

    @Test
    void parsedRowProducesStableDigestAcrossExecutorAndWriter() {
        AdsPublishedDwsOrderDailySource.ConsistentDailyMetric metric = baseline(2);
        AdsMeituanOrderDailyMetricOutputTypeWriter writer =
                new AdsMeituanOrderDailyMetricOutputTypeWriter(
                        mock(DorisAdsMeituanOrderDailyMetricWriter.class), mapper);

        var first = (AdsMeituanOrderDailyMetricRow) writer.parse(
                executorReturning(metric).execute(context(STAT_DATE)).outputContent(), IDENTITY);
        var second = (AdsMeituanOrderDailyMetricRow) writer.parse(
                executorReturning(metric).execute(context(STAT_DATE)).outputContent(), IDENTITY);

        assertThat(first.contentDigest()).isEqualTo(second.contentDigest());
        assertThat(first.canonicalBytes()).isEqualTo(second.canonicalBytes());
    }

    private MeituanOrderAdsDailyMetricExecutor executorReturning(
            AdsPublishedDwsOrderDailySource.ConsistentDailyMetric metric) {
        AdsPublishedDwsOrderDailySource source = mock(AdsPublishedDwsOrderDailySource.class);
        when(source.readDailyMetric(anyString())).thenReturn(Optional.ofNullable(metric));
        return new MeituanOrderAdsDailyMetricExecutor(mapper, source);
    }

    private static AdsPublishedDwsOrderDailySource.ConsistentDailyMetric baseline(int sourceRows) {
        return new AdsPublishedDwsOrderDailySource.ConsistentDailyMetric(
                STAT_DATE,
                2L, 1L, 1L,
                sourceRows,
                AdsMeituanOrderDailyMetricRow.SOURCE_DATASET_ID,
                "meituan-order-dws-daily/v1+Asia/Shanghai",
                EVIDENCE_DIGEST,
                List.of("t1|a1|1|1"));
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
                "task-ads-1", "attempt-ads-1", 1, MeituanOrderAdsDailyMetricExecutor.TASK_TYPE,
                "pipeline-1", "v1",
                List.of(new com.mtx.dataplatform.contracts.TaskExecutionRequestedPayload
                        .ImmutableReference(DwsWindowReference.format(statDate),
                                DwsWindowReference.version(statDate))),
                List.of());
    }
}
