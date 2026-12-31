package com.mtx.dataplatform.workerruntime.execution.executor;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.example.DwsMeituanOrderStatusDailyRow;
import com.mtx.dataplatform.contracts.window.DwsWindowReference;
import com.mtx.dataplatform.workerruntime.execution.ClaimOutputTypeWriter.ClaimIdentity;
import com.mtx.dataplatform.workerruntime.execution.ExecutionRegistrationSnapshotLoader;
import com.mtx.dataplatform.workerruntime.execution.dws.DwdOrderDailyAggregateSource;
import com.mtx.dataplatform.workerruntime.execution.dws.PublishedDwdOrderDailySource;
import com.mtx.dataplatform.workerruntime.execution.output.DorisDwsMeituanOrderStatusDailyWriter;
import com.mtx.dataplatform.workerruntime.execution.output.DwsMeituanOrderStatusDailyOutputTypeWriter;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 契约测试：把 Executor 的<b>真实输出字节</b>直接喂给生产解析器
 * {@link DwsMeituanOrderStatusDailyOutputTypeWriter#parse}。
 *
 * <p><b>本测试不可省略</b>：E2-02-03（{@code item_count}）与 E3-01 已两次出现
 * 「Executor 输出与生产解析器不一致」的缺陷 —— Executor 把数值列序列化为 JSON 数字，
 * 而 {@code ClaimOutputContentParser} 只接受 {@code isTextual()}，导致写入期才失败。
 * 单元测试若各自 mock 对方，就永远抓不到这类缺陷。</p>
 */
class DwsOutputContractTest {

    private static final String STAT_DATE = "2026-12-23";
    private static final ClaimIdentity IDENTITY = new ClaimIdentity("task-1", "attempt-1", 1L, 1L);

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void executorOutputIsAcceptedByProductionParserAndFieldsMatchExactly() {
        DwdOrderDailyAggregateSource.DailyAggregate aggregate =
                new DwdOrderDailyAggregateSource.DailyAggregate(
                        STAT_DATE,
                        5L, 2L, 1L, 0L, 0L, 1L, 0L, 1L, 1L,
                        "2026-12-23T05:17:06Z",
                        "d6dac498b367b21f421bfc5df979cdbff2cbeef1b7a500af690cda0014214fdd");
        WorkerExecutionResult result = executeWith(aggregate);
        assertThat(result.outcome()).isEqualTo(WorkerExecutionResult.Outcome.SUCCEEDED);

        // 真实输出字节 → 生产解析器。
        DwsMeituanOrderStatusDailyOutputTypeWriter writer =
                new DwsMeituanOrderStatusDailyOutputTypeWriter(
                        mock(DorisDwsMeituanOrderStatusDailyWriter.class), mapper);
        DwsMeituanOrderStatusDailyRow row = (DwsMeituanOrderStatusDailyRow)
                writer.parse(result.outputContent(), IDENTITY);

        // 逐字段相等：解析结果必须与聚合结果一致，不得有任何静默转换。
        assertThat(row.statDate()).isEqualTo(aggregate.statDate());
        assertThat(row.aggregateRuleVersion())
                .isEqualTo(DwsMeituanOrderStatusDailyRow.AGGREGATE_RULE_VERSION);
        assertThat(row.dwdRowCount()).isEqualTo(aggregate.dwdRowCount());
        assertThat(row.orderCountTotal()).isEqualTo(aggregate.orderCountTotal());
        assertThat(row.orderCountAccepted()).isEqualTo(aggregate.orderCountAccepted());
        assertThat(row.orderCountCompleted()).isEqualTo(aggregate.orderCountCompleted());
        assertThat(row.orderCountCancelled()).isEqualTo(aggregate.orderCountCancelled());
        assertThat(row.orderCountUnverified()).isEqualTo(aggregate.orderCountUnverified());
        assertThat(row.orderCountUnknown()).isEqualTo(aggregate.orderCountUnknown());
        assertThat(row.orderCountBusinessUsable()).isEqualTo(aggregate.orderCountBusinessUsable());
        assertThat(row.orderCountNotBusinessUsable())
                .isEqualTo(aggregate.orderCountNotBusinessUsable());
        assertThat(row.latestSourceEventAt()).isEqualTo(aggregate.latestSourceEventAt());
        assertThat(row.sourceEvidenceDigest()).isEqualTo(aggregate.sourceEvidenceDigest());
        // 身份由 ClaimIdentity 注入，Executor 未参与。
        assertThat(row.taskId()).isEqualTo("task-1");
        assertThat(row.attemptId()).isEqualTo("attempt-1");
    }

    @Test
    void everyCountColumnIsSerializedAsJsonString() throws Exception {
        DwdOrderDailyAggregateSource.DailyAggregate aggregate =
                new DwdOrderDailyAggregateSource.DailyAggregate(
                        STAT_DATE, 6L, 2L, 1L, 1L, 0L, 0L, 0L, 2L, 0L,
                        "2026-12-23T06:30:00Z", "b".repeat(64));
        var row = mapper.readTree(executeWith(aggregate).outputContent()).get("rows").get(0);

        // 这是本次契约测试的核心断言：数值列必须是字符串。
        for (String column : List.of("dwd_row_count", "order_count_total",
                "order_count_accepted", "order_count_completed", "order_count_cancelled",
                "order_count_unverified", "order_count_unknown",
                "order_count_business_usable", "order_count_not_business_usable")) {
            assertThat(row.get(column).isTextual())
                    .as("%s must be a JSON string so the production parser accepts it", column)
                    .isTrue();
        }
    }

    @Test
    void parsedRowProducesStableDigestAcrossExecutorAndWriter() {
        // 同一聚合结果必须产生同一 Content Digest，供 Manifest 与物理核验比对。
        DwdOrderDailyAggregateSource.DailyAggregate aggregate =
                new DwdOrderDailyAggregateSource.DailyAggregate(
                        STAT_DATE, 5L, 2L, 1L, 0L, 0L, 1L, 0L, 1L, 1L,
                        "2026-12-23T05:17:06Z",
                        "d6dac498b367b21f421bfc5df979cdbff2cbeef1b7a500af690cda0014214fdd");
        DwsMeituanOrderStatusDailyOutputTypeWriter writer =
                new DwsMeituanOrderStatusDailyOutputTypeWriter(
                        mock(DorisDwsMeituanOrderStatusDailyWriter.class), mapper);

        var first = (DwsMeituanOrderStatusDailyRow) writer.parse(
                executeWith(aggregate).outputContent(), IDENTITY);
        var second = (DwsMeituanOrderStatusDailyRow) writer.parse(
                executeWith(aggregate).outputContent(), IDENTITY);

        assertThat(first.contentDigest()).isEqualTo(second.contentDigest());
        assertThat(first.canonicalBytes()).isEqualTo(second.canonicalBytes());
    }

    private WorkerExecutionResult executeWith(
            DwdOrderDailyAggregateSource.DailyAggregate aggregate) {
        PublishedDwdOrderDailySource source = mock(PublishedDwdOrderDailySource.class);
        when(source.aggregate(anyString())).thenReturn(Optional.of(aggregate));
        MeituanOrderDwsDailyAggregateExecutor executor =
                new MeituanOrderDwsDailyAggregateExecutor(mapper, source);

        var snapshot = new ExecutionRegistrationSnapshotLoader.ExecutionSnapshot(
                1, "event-1", Instant.parse("2026-12-23T00:00:00Z"),
                "task-1", "attempt-1", 1, MeituanOrderDwsDailyAggregateExecutor.TASK_TYPE,
                "pipeline-1", "v1",
                List.of(new com.mtx.dataplatform.contracts.TaskExecutionRequestedPayload
                        .ImmutableReference(DwsWindowReference.format(STAT_DATE),
                                DwsWindowReference.version(STAT_DATE))),
                List.of());
        var input = new ResolvedExecutionInput(
                DwsWindowReference.format(STAT_DATE), DwsWindowReference.version(STAT_DATE),
                "application/json",
                DwsWindowReference.canonicalWindowJson(STAT_DATE).getBytes(StandardCharsets.UTF_8));
        return executor.execute(new WorkerExecutionContext(snapshot, List.of(input)));
    }
}
