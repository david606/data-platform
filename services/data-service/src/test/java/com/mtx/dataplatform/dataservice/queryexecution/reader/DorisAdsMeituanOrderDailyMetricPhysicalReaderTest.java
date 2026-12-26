package com.mtx.dataplatform.dataservice.queryexecution.reader;

import com.mtx.dataplatform.contracts.example.AdsMeituanOrderDailyMetricRow;
import com.mtx.dataplatform.dataservice.queryexecution.QueryCancellationContext;
import com.mtx.dataplatform.dataservice.queryexecution.QueryExecutionDeadline;
import com.mtx.dataplatform.dataservice.queryexecution.QueryExecutionService;
import com.mtx.dataplatform.dataservice.queryexecution.QueryPlanner;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 验证 ADS 指标物理 Reader 的 Schema 核验、Manifest 证据核验、投影类型与路由隔离。
 *
 * <p>Mock JDBC，不连接 Doris；与真实 Doris 集成测试严格区分。</p>
 *
 * <p><b>本类最关键的一条（任务要求「正式查询只返回已发布 Manifest 对应的 ADS 成员」）</b>：
 * Reader 只按计划里的 Manifest 成员逐个精确读取，SQL 里<b>没有</b> {@code stat_date} 条件，
 * 也不做任何范围扫描。因此「只返回已发布成员」是结构约束而不是运行时策略 ——
 * 成员之外的物理行在本类里根本没有读取路径。</p>
 */
class DorisAdsMeituanOrderDailyMetricPhysicalReaderTest {

    private static final String LOCATOR =
            "doris://data_platform_poc/ads_meituan_order_daily_metric/task-ads-1/attempt-ads-1/7/1";
    private static final String DWS_RULE = "meituan-order-dws-daily/v1+Asia/Shanghai";
    private static final String EVIDENCE_DIGEST =
            "d6dac498b367b21f421bfc5df979cdbff2cbeef1b7a500af690cda0014214fdd";

    private static final AdsMeituanOrderDailyMetricRow ROW = new AdsMeituanOrderDailyMetricRow(
            "task-ads-1", "attempt-ads-1", 7, 1,
            "2026-12-23",
            AdsMeituanOrderDailyMetricRow.METRIC_RULE_VERSION,
            2L, 1L, 1L, 2L,
            AdsMeituanOrderDailyMetricRow.SOURCE_DATASET_ID,
            DWS_RULE, EVIDENCE_DIGEST);

    @Test
    void readsOneSchemaAndManifestVerifiedRowWithLongProjections() throws Exception {
        Fixture fixture = fixture(ROW, true, false, true);

        PhysicalReadResult result = reader(fixture.dataSource()).read(
                plan(member(ROW, LOCATOR)), QueryExecutionDeadline.start(Duration.ofSeconds(8)),
                new QueryCancellationContext());

        assertThat(result.totalRows()).isEqualTo(1);
        Map<String, Object> row = result.rows().getFirst();

        // 投影键是逻辑字段 ID（field.*），不是物理列名。
        assertThat(row).containsEntry("field.stat-date", "2026-12-23");
        assertThat(row).containsEntry("field.metric-rule-version",
                AdsMeituanOrderDailyMetricRow.METRIC_RULE_VERSION);
        // 计数列必须是 Long，与契约的 LogicalType.LONG 一致（不能是 String，否则数值过滤永远匹配不上）。
        assertThat(row).containsEntry("field.order-count-total", 2L);
        assertThat(row).containsEntry("field.order-count-business-usable", 1L);
        assertThat(row).containsEntry("field.order-count-not-business-usable", 1L);
        assertThat(row).containsEntry("field.source-dws-row-count", 2L);
        assertThat(row).containsEntry("field.source-dataset-id",
                AdsMeituanOrderDailyMetricRow.SOURCE_DATASET_ID);
        assertThat(row).containsEntry("field.source-aggregate-rule-version", DWS_RULE);
        assertThat(row).containsEntry("field.source-dws-evidence-digest", EVIDENCE_DIGEST);

        verify(fixture.connection()).prepareStatement(
                DorisAdsMeituanOrderDailyMetricPhysicalReader.DESCRIBE_SQL);
        verify(fixture.connection()).prepareStatement(
                DorisAdsMeituanOrderDailyMetricPhysicalReader.SELECT_SQL);
        verify(fixture.statement()).setString(1, "task-ads-1");
        verify(fixture.statement()).setString(2, "attempt-ads-1");
        verify(fixture.statement()).setLong(3, 7L);
        verify(fixture.statement()).setLong(4, 1L);
        verify(fixture.statement()).setQueryTimeout(anyInt());
        verify(fixture.statement()).setMaxRows(2);
    }

    /**
     * 只返回已发布 Manifest 成员：SQL 不含 {@code stat_date} 过滤，也不含范围扫描。
     *
     * <p>这条断言把「不直接暴露整张物理表」固化为可执行事实：一旦有人为了「方便」加上
     * {@code WHERE stat_date = ?} 的全表扫描，本测试会立刻失败。</p>
     */
    @Test
    void selectSqlIsBoundToClaimIdentityAndNeverScansByStatDate() {
        String sql = DorisAdsMeituanOrderDailyMetricPhysicalReader.SELECT_SQL;

        assertThat(sql).contains("WHERE task_id = ?");
        assertThat(sql).contains("AND attempt_id = ?");
        assertThat(sql).contains("AND fencing_token = ?");
        assertThat(sql).contains("AND claim_generation = ?");
        // 不得按业务列过滤：stat_date 是 VALUE 列，不是物理定位依据。
        assertThat(sql).doesNotContain("stat_date = ?");
        assertThat(sql).doesNotContain("stat_date >");
        assertThat(sql).doesNotContain("BETWEEN");
        assertThat(sql).doesNotContain(" ORDER BY ");
        // 恰好 4 个绑定参数，与 Claim 四元组一一对应。
        assertThat(sql.chars().filter(character -> character == '?').count()).isEqualTo(4);
    }

    @Test
    void rejectsMissingRow() throws Exception {
        Fixture fixture = fixture(ROW, false, false, true);
        assertViolation(() -> reader(fixture.dataSource()).read(plan(member(ROW, LOCATOR)),
                        QueryExecutionDeadline.start(Duration.ofSeconds(8)), new QueryCancellationContext()),
                "DORIS_ADS_MEITUAN_ORDER_DAILY_METRIC_NOT_FOUND");
    }

    @Test
    void rejectsAmbiguousRows() throws Exception {
        Fixture fixture = fixture(ROW, true, true, true);
        assertViolation(() -> reader(fixture.dataSource()).read(plan(member(ROW, LOCATOR)),
                        QueryExecutionDeadline.start(Duration.ofSeconds(8)), new QueryCancellationContext()),
                "DORIS_ADS_MEITUAN_ORDER_DAILY_METRIC_RESULT_AMBIGUOUS");
    }

    @Test
    void rejectsLiveSchemaMismatchBeforeSelectingAnyRow() throws Exception {
        Fixture fixture = fixture(ROW, true, false, false);
        assertViolation(() -> reader(fixture.dataSource()).read(plan(member(ROW, LOCATOR)),
                        QueryExecutionDeadline.start(Duration.ofSeconds(8)), new QueryCancellationContext()),
                "DORIS_ADS_MEITUAN_ORDER_DAILY_METRIC_SCHEMA_MISMATCH");
        verify(fixture.connection(), never()).prepareStatement(
                DorisAdsMeituanOrderDailyMetricPhysicalReader.SELECT_SQL);
    }

    @Test
    void rejectsManifestObjectVersionMismatchBeforeReturningRow() throws Exception {
        Fixture fixture = fixture(ROW, true, false, true);
        QueryPlanner.PhysicalMember original = member(ROW, LOCATOR);
        QueryPlanner.PhysicalMember invalid = new QueryPlanner.PhysicalMember(
                original.objectKey(), original.objectKind(), original.physicalLocator(),
                "sha256:" + "0".repeat(64), original.schemaDigest(), original.contentDigest(),
                original.rowCount(), original.byteSize(),
                original.storageEngine(), original.storageProfileId());

        assertViolation(() -> reader(fixture.dataSource()).read(plan(invalid),
                        QueryExecutionDeadline.start(Duration.ofSeconds(8)), new QueryCancellationContext()),
                "DORIS_ADS_MEITUAN_ORDER_DAILY_METRIC_PHYSICAL_OBJECT_VERSION_MISMATCH");
    }

    @Test
    void rejectsManifestContentDigestMismatchBeforeReturningRow() throws Exception {
        Fixture fixture = fixture(ROW, true, false, true);
        QueryPlanner.PhysicalMember original = member(ROW, LOCATOR);
        QueryPlanner.PhysicalMember invalid = new QueryPlanner.PhysicalMember(
                original.objectKey(), original.objectKind(), original.physicalLocator(),
                original.physicalObjectVersion(), original.schemaDigest(), "0".repeat(64),
                original.rowCount(), original.byteSize(),
                original.storageEngine(), original.storageProfileId());

        assertViolation(() -> reader(fixture.dataSource()).read(plan(invalid),
                        QueryExecutionDeadline.start(Duration.ofSeconds(8)), new QueryCancellationContext()),
                "DORIS_ADS_MEITUAN_ORDER_DAILY_METRIC_CONTENT_DIGEST_MISMATCH");
    }

    @Test
    void rejectsManifestSchemaDigestMismatchBeforeOpeningAConnection() throws Exception {
        Fixture fixture = fixture(ROW, true, false, true);
        QueryPlanner.PhysicalMember original = member(ROW, LOCATOR);
        QueryPlanner.PhysicalMember invalid = new QueryPlanner.PhysicalMember(
                original.objectKey(), original.objectKind(), original.physicalLocator(),
                original.physicalObjectVersion(), "a".repeat(64), original.contentDigest(),
                original.rowCount(), original.byteSize(),
                original.storageEngine(), original.storageProfileId());

        assertViolation(() -> reader(fixture.dataSource()).read(plan(invalid),
                        QueryExecutionDeadline.start(Duration.ofSeconds(8)), new QueryCancellationContext()),
                "DORIS_ADS_MEITUAN_ORDER_DAILY_METRIC_SCHEMA_DIGEST_MISMATCH");
        verify(fixture.dataSource(), never()).getConnection();
    }

    @Test
    void rejectsLocatorPointingAtAnotherDatabaseOrTable() throws Exception {
        Fixture fixture = fixture(ROW, true, false, true);
        assertViolation(() -> reader(fixture.dataSource()).read(
                        plan(member(ROW,
                                "doris://trade_warehouse/ads_meituan_order_daily_metric/task-ads-1/attempt-ads-1/7/1")),
                        QueryExecutionDeadline.start(Duration.ofSeconds(8)), new QueryCancellationContext()),
                "DORIS_ADS_MEITUAN_ORDER_DAILY_METRIC_PHYSICAL_LOCATOR_INVALID");

        // 表名指向 DWS 也必须拒绝：ADS 与 DWS 是两条独立链路，不能互相读取。
        assertViolation(() -> reader(fixture.dataSource()).read(
                        plan(member(ROW,
                                "doris://data_platform_poc/dws_meituan_order_status_daily/task-ads-1/attempt-ads-1/7/1")),
                        QueryExecutionDeadline.start(Duration.ofSeconds(8)), new QueryCancellationContext()),
                "DORIS_ADS_MEITUAN_ORDER_DAILY_METRIC_PHYSICAL_LOCATOR_INVALID");
        verify(fixture.dataSource(), never()).getConnection();
    }

    @Test
    void rejectsManifestBoundToAnotherStorageProfile() throws Exception {
        Fixture fixture = fixture(ROW, true, false, true);
        QueryPlanner.PhysicalMember original = member(ROW, LOCATOR);
        QueryPlanner.PhysicalMember wrongProfile = new QueryPlanner.PhysicalMember(
                original.objectKey(), original.objectKind(), original.physicalLocator(),
                original.physicalObjectVersion(), original.schemaDigest(), original.contentDigest(),
                original.rowCount(), original.byteSize(), "DORIS",
                "doris-example-dws-meituan-order-status-daily-v1");

        assertViolation(() -> reader(fixture.dataSource()).read(plan(wrongProfile),
                        QueryExecutionDeadline.start(Duration.ofSeconds(8)), new QueryCancellationContext()),
                "DORIS_ADS_MEITUAN_ORDER_DAILY_METRIC_STORAGE_PROFILE_MISMATCH");
        verify(fixture.dataSource(), never()).getConnection();
    }

    @Test
    void declaresItsOwnStorageProfileOnly() {
        DorisAdsMeituanOrderDailyMetricPhysicalReader reader =
                new DorisAdsMeituanOrderDailyMetricPhysicalReader(
                        mock(DataSource.class), Duration.ofMillis(250));

        assertThat(reader.storageEngine()).isEqualTo("DORIS");
        assertThat(reader.storageProfileId())
                .isEqualTo("doris-example-ads-meituan-order-daily-metric-v1");
        // 不得与 DWS 共用 Profile，否则路由歧义。
        assertThat(reader.storageProfileId())
                .isNotEqualTo("doris-example-dws-meituan-order-status-daily-v1");
    }

    // ---------------------------------------------------------------- fixtures

    private static void assertViolation(org.assertj.core.api.ThrowableAssert.ThrowingCallable action,
                                       String expectedCode) {
        assertThatThrownBy(action)
                .isInstanceOf(QueryExecutionService.ReaderContractViolationException.class)
                .hasMessageContaining(expectedCode);
    }

    private static DorisAdsMeituanOrderDailyMetricPhysicalReader reader(DataSource dataSource) {
        return new DorisAdsMeituanOrderDailyMetricPhysicalReader(dataSource, Duration.ofMillis(250));
    }

    private static QueryPlanner.PhysicalMember member(AdsMeituanOrderDailyMetricRow row, String locator) {
        return new QueryPlanner.PhysicalMember(
                AdsMeituanOrderDailyMetricRow.TABLE, "OBJECT", locator,
                "sha256:" + row.contentDigest(), AdsMeituanOrderDailyMetricRow.schemaDigest(),
                row.contentDigest(), 1L, (long) row.canonicalBytes().length,
                "DORIS", AdsMeituanOrderDailyMetricRow.STORAGE_PROFILE_ID);
    }

    private static QueryPlanner.LogicalQueryPlan plan(QueryPlanner.PhysicalMember member) {
        return new QueryPlanner.LogicalQueryPlan(
                "ads-meituan-order-daily-metric.search", "v1",
                "dataset.example.ads-meituan-order-daily-metric", "version-1", "publication-1",
                1, "manifest-1", "a".repeat(64), "2",
                com.mtx.dataplatform.contracts.example.AdsMeituanOrderDailyMetricReadModel
                        .datasetReadContract().identity(),
                com.mtx.dataplatform.contracts.QueryDefinitionDigestCalculator.PROFILE, "c".repeat(64),
                new com.mtx.dataplatform.contracts.QueryDefinition.PagePolicy(10, 100),
                new com.mtx.dataplatform.contracts.QueryDefinition.ExecutionLimits(100, 10_000, 1, 0),
                AdsMeituanOrderDailyMetricRow.LOGICAL_OBJECT_ID,
                AdsMeituanOrderDailyMetricRow.TABLE,
                List.of(member),
                List.of(
                        new QueryPlanner.FieldBinding("field.stat-date", "stat_date"),
                        new QueryPlanner.FieldBinding("field.metric-rule-version", "metric_rule_version"),
                        new QueryPlanner.FieldBinding("field.order-count-total", "order_count_total"),
                        new QueryPlanner.FieldBinding("field.order-count-business-usable",
                                "order_count_business_usable"),
                        new QueryPlanner.FieldBinding("field.order-count-not-business-usable",
                                "order_count_not_business_usable"),
                        new QueryPlanner.FieldBinding("field.source-dws-row-count",
                                "source_dws_row_count"),
                        new QueryPlanner.FieldBinding("field.source-dataset-id", "source_dataset_id"),
                        new QueryPlanner.FieldBinding("field.source-aggregate-rule-version",
                                "source_aggregate_rule_version"),
                        new QueryPlanner.FieldBinding("field.source-dws-evidence-digest",
                                "source_dws_evidence_digest")),
                List.of(), List.of(), Map.of(), 1, 10);
    }

    private static Fixture fixture(AdsMeituanOrderDailyMetricRow row, boolean found, boolean ambiguous,
                                   boolean schemaMatches) throws SQLException {
        DataSource dataSource = mock(DataSource.class);
        Connection connection = mock(Connection.class);
        PreparedStatement describe = mock(PreparedStatement.class);
        PreparedStatement select = mock(PreparedStatement.class);
        ResultSet schemaRows = mock(ResultSet.class);
        ResultSet rowRows = mock(ResultSet.class);

        when(dataSource.getConnection()).thenReturn(connection);
        when(connection.prepareStatement(
                DorisAdsMeituanOrderDailyMetricPhysicalReader.DESCRIBE_SQL)).thenReturn(describe);
        when(connection.prepareStatement(
                DorisAdsMeituanOrderDailyMetricPhysicalReader.SELECT_SQL)).thenReturn(select);
        when(describe.executeQuery()).thenReturn(schemaRows);
        when(select.executeQuery()).thenReturn(rowRows);

        List<String[]> schema = schemaMatches ? expectedSchema() : mismatchedSchema();
        AtomicInteger schemaIndex = new AtomicInteger(-1);
        when(schemaRows.next()).thenAnswer(invocation -> schemaIndex.incrementAndGet() < schema.size());
        when(schemaRows.getString("Field")).thenAnswer(invocation -> schema.get(schemaIndex.get())[0]);
        when(schemaRows.getString("Type")).thenAnswer(invocation -> schema.get(schemaIndex.get())[1]);
        when(schemaRows.getString("Null")).thenAnswer(invocation -> schema.get(schemaIndex.get())[2]);
        when(schemaRows.getString("Key")).thenAnswer(invocation -> schema.get(schemaIndex.get())[3]);

        AtomicInteger rowIndex = new AtomicInteger(-1);
        int totalRows = !found ? 0 : (ambiguous ? 2 : 1);
        when(rowRows.next()).thenAnswer(invocation -> rowIndex.incrementAndGet() < totalRows);

        when(rowRows.getString(eq("task_id"))).thenReturn(row.taskId());
        when(rowRows.getString(eq("attempt_id"))).thenReturn(row.attemptId());
        when(rowRows.getLong(eq("fencing_token"))).thenReturn(row.fencingToken());
        when(rowRows.getLong(eq("claim_generation"))).thenReturn(row.claimGeneration());
        when(rowRows.getString(eq("stat_date"))).thenReturn(row.statDate());
        when(rowRows.getString(eq("metric_rule_version"))).thenReturn(row.metricRuleVersion());
        when(rowRows.getLong(eq("order_count_total"))).thenReturn(row.orderCountTotal());
        when(rowRows.getLong(eq("order_count_business_usable")))
                .thenReturn(row.orderCountBusinessUsable());
        when(rowRows.getLong(eq("order_count_not_business_usable")))
                .thenReturn(row.orderCountNotBusinessUsable());
        when(rowRows.getLong(eq("source_dws_row_count"))).thenReturn(row.sourceDwsRowCount());
        when(rowRows.getString(eq("source_dataset_id"))).thenReturn(row.sourceDatasetId());
        when(rowRows.getString(eq("source_aggregate_rule_version")))
                .thenReturn(row.sourceAggregateRuleVersion());
        when(rowRows.getString(eq("source_dws_evidence_digest")))
                .thenReturn(row.sourceDwsEvidenceDigest());

        return new Fixture(dataSource, connection, select);
    }

    private static List<String[]> expectedSchema() {
        return List.of(
                new String[]{"task_id", "varchar(128)", "No", "true"},
                new String[]{"attempt_id", "varchar(128)", "No", "true"},
                new String[]{"fencing_token", "bigint", "No", "true"},
                new String[]{"claim_generation", "bigint", "No", "true"},
                new String[]{"stat_date", "varchar(10)", "No", "false"},
                new String[]{"metric_rule_version", "varchar(64)", "No", "false"},
                new String[]{"order_count_total", "bigint", "No", "false"},
                new String[]{"order_count_business_usable", "bigint", "No", "false"},
                new String[]{"order_count_not_business_usable", "bigint", "No", "false"},
                new String[]{"source_dws_row_count", "bigint", "No", "false"},
                new String[]{"source_dataset_id", "varchar(128)", "No", "false"},
                new String[]{"source_aggregate_rule_version", "varchar(64)", "No", "false"},
                new String[]{"source_dws_evidence_digest", "char(64)", "No", "false"});
    }

    private static List<String[]> mismatchedSchema() {
        List<String[]> schema = new ArrayList<>(expectedSchema());
        // 模拟物理表把零可空列之一建成可空：Reader 必须拒绝而不是继续读。
        schema.set(12, new String[]{"source_dws_evidence_digest", "char(64)", "Yes", "false"});
        return schema;
    }

    private record Fixture(DataSource dataSource, Connection connection, PreparedStatement statement) { }
}
