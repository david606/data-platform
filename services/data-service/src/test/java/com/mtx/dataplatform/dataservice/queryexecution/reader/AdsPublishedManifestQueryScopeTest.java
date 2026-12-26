package com.mtx.dataplatform.dataservice.queryexecution.reader;

import com.mtx.dataplatform.contracts.DatasetReadContract;
import com.mtx.dataplatform.contracts.PublishedDatasetSnapshot;
import com.mtx.dataplatform.contracts.QueryDefinition;
import com.mtx.dataplatform.contracts.example.AdsMeituanOrderDailyMetricReadModel;
import com.mtx.dataplatform.contracts.example.AdsMeituanOrderDailyMetricRow;
import com.mtx.dataplatform.dataservice.publication.PublishedDatasetReadResolutionService;
import com.mtx.dataplatform.dataservice.publication.ResolvedDatasetReadContext;
import com.mtx.dataplatform.dataservice.queryexecution.QueryCancellationContext;
import com.mtx.dataplatform.dataservice.queryexecution.QueryExecutionDeadline;
import com.mtx.dataplatform.dataservice.queryexecution.QueryExecutionService;
import com.mtx.dataplatform.dataservice.queryexecution.QueryRequestValidator;
import com.mtx.dataplatform.dataservice.queryregistry.QueryDefinitionResolver;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 正式查询只返回已发布 Manifest 对应的 ADS 成员。
 *
 * <p><b>本测试为什么必须存在</b>：任务要求「查询结果必须受 Published Pointer 和 Manifest 成员约束，
 * 不直接暴露整张物理表」。本测试用真实链路证明它：</p>
 * <ol>
 *   <li>真实 {@link QueryPlanner} + 真实 ADS Read Contract / Query Definition；</li>
 *   <li>真实 {@link DorisAdsMeituanOrderDailyMetricPhysicalReader}，只接一个受控 DataSource；</li>
 *   <li>该 DataSource 模拟「物理表里同时存在已发布成员与一条<b>未发布</b>的 ADS 行」。</li>
 * </ol>
 *
 * <p>结论断言：查询只读到 2 条已发布成员，<b>未发布的那一行从未被查询</b>（记录所有 SQL 绑定参数后断言）。
 * 若有人把 Reader 改成按 {@code stat_date} 扫描整表，本测试会立刻失败。</p>
 */
class AdsPublishedManifestQueryScopeTest {

    private static final String DATASET_ID = AdsMeituanOrderDailyMetricReadModel.DATASET_ID;
    private static final String STAT_DATE = "2026-12-23";
    private static final String DWS_RULE = "meituan-order-dws-daily/v1+Asia/Shanghai";
    private static final String EVIDENCE_DIGEST =
            "d6dac498b367b21f421bfc5df979cdbff2cbeef1b7a500af690cda0014214fdd";

    /** 两条已发布成员（同一统计日、业务值一致），与一条未发布行。 */
    private static final AdsMeituanOrderDailyMetricRow PUBLISHED_A = publishedRow("task-ads-a", "attempt-a");
    private static final AdsMeituanOrderDailyMetricRow PUBLISHED_B = publishedRow("task-ads-b", "attempt-b");
    private static final AdsMeituanOrderDailyMetricRow UNPUBLISHED =
            publishedRow("task-ads-unpublished", "attempt-x");

    @Test
    void queryReturnsOnlyPublishedManifestMembersAndNeverQueriesTheRest() throws Exception {
        RecordingDataSource dataSource = new RecordingDataSource(
                List.of(PUBLISHED_A, PUBLISHED_B, UNPUBLISHED));

        QueryExecutionService.QueryExecutionResult result = service(dataSource).execute(
                DATASET_ID,
                AdsMeituanOrderDailyMetricReadModel.QUERY_ID,
                AdsMeituanOrderDailyMetricReadModel.QUERY_VERSION,
                new QueryRequestValidator.QueryRequest(
                        Map.of(AdsMeituanOrderDailyMetricReadModel.STAT_DATE_PARAMETER, STAT_DATE),
                        List.of(AdsMeituanOrderDailyMetricReadModel.STAT_DATE_EQUALS_TEMPLATE),
                        List.of(), 1, 10));

        // 只返回两条已发布成员；未发布行不在结果中。
        assertThat(result.totalRows()).isEqualTo(2L);
        assertThat(result.rows()).hasSize(2);
        assertThat(result.rows()).allSatisfy(row ->
                assertThat(row).containsEntry("field.stat-date", STAT_DATE));
        assertThat(result.datasetVersionId()).isEqualTo("version-ads-1");
        assertThat(result.pointerRevision()).isEqualTo(4L);

        // 关键断言：Reader 只为两个已发布成员各发起一次精确读取，
        // 未发布行 (task-ads-unpublished/attempt-x) 从未出现在任何绑定参数里。
        assertThat(dataSource.rowQueries()).containsExactly(
                "task-ads-a|attempt-a|1|1",
                "task-ads-b|attempt-b|1|1");
        assertThat(dataSource.rowQueries()).doesNotContain("task-ads-unpublished|attempt-x|1|1");
        // 不存在按 stat_date 过滤的扫描：所有行查询都带完整 Claim 四元组。
        assertThat(dataSource.queriesWithoutClaimIdentity()).isZero();
    }

    @Test
    void queryFailsWhenThePublishedMemberRowIsMissingFromThePhysicalTable() throws Exception {
        // 物理表里只有未发布行与其中一条已发布成员：缺成员必须失败，而不是返回部分结果。
        RecordingDataSource dataSource = new RecordingDataSource(List.of(PUBLISHED_A, UNPUBLISHED));

        assertThatThrownBy(() -> service(dataSource).execute(
                DATASET_ID,
                AdsMeituanOrderDailyMetricReadModel.QUERY_ID,
                AdsMeituanOrderDailyMetricReadModel.QUERY_VERSION,
                new QueryRequestValidator.QueryRequest(
                        Map.of(AdsMeituanOrderDailyMetricReadModel.STAT_DATE_PARAMETER, STAT_DATE),
                        List.of(AdsMeituanOrderDailyMetricReadModel.STAT_DATE_EQUALS_TEMPLATE),
                        List.of(), 1, 10)))
                .isInstanceOf(QueryExecutionService.ReaderContractViolationException.class)
                .hasMessageContaining("DORIS_ADS_MEITUAN_ORDER_DAILY_METRIC_NOT_FOUND");
    }

    // ---------------------------------------------------------------- wiring

    private static QueryExecutionService service(DataSource dataSource) {
        PublishedDatasetReadResolutionService publicationResolver =
                mock(PublishedDatasetReadResolutionService.class);
        QueryDefinitionResolver definitionResolver = mock(QueryDefinitionResolver.class);

        DatasetReadContract contract = AdsMeituanOrderDailyMetricReadModel.datasetReadContract();
        QueryDefinition definition = AdsMeituanOrderDailyMetricReadModel.queryDefinition();
        PublishedDatasetSnapshot snapshot = snapshot();
        ResolvedDatasetReadContext context = new ResolvedDatasetReadContext(
                snapshot, contract, contract.identity());

        when(publicationResolver.resolveContext(eq(DATASET_ID), any(QueryExecutionDeadline.class)))
                .thenReturn(context);
        when(definitionResolver.resolveExact(eq(DATASET_ID),
                eq(AdsMeituanOrderDailyMetricReadModel.QUERY_ID),
                eq(AdsMeituanOrderDailyMetricReadModel.QUERY_VERSION),
                any(QueryExecutionDeadline.class)))
                .thenReturn(definition);

        StorageProfileProperties profiles = new StorageProfileProperties();
        profiles.setStorageProfiles(List.of(new StorageProfileProperties.Profile(
                "DORIS", AdsMeituanOrderDailyMetricRow.STORAGE_PROFILE_ID)));
        PhysicalReaderRegistry registry = new PhysicalReaderRegistry(
                List.of(new DorisAdsMeituanOrderDailyMetricPhysicalReader(
                        dataSource, Duration.ofMillis(250))),
                profiles);

        return new QueryExecutionService(publicationResolver, definitionResolver, registry);
    }

    /** 已发布快照只含两个成员 —— 未发布行不在成员集合里，因此不进入查询计划。 */
    private static PublishedDatasetSnapshot snapshot() {
        return new PublishedDatasetSnapshot(
                DATASET_ID,
                "version-ads-1", "v1",
                "publication-ads-1", "PUBLISH",
                4L,
                "manifest-ads-1", "b".repeat(64), "2",
                1L,
                AdsMeituanOrderDailyMetricReadModel.SCHEMA_VERSION,
                AdsMeituanOrderDailyMetricReadModel.CONTRACT_ID,
                AdsMeituanOrderDailyMetricReadModel.CONTRACT_VERSION,
                AdsMeituanOrderDailyMetricReadModel.datasetReadContract().identity().contractDigest(),
                2,
                LocalDateTime.of(2026, 12, 24, 9, 0),
                List.of(member(PUBLISHED_A), member(PUBLISHED_B)));
    }

    private static PublishedDatasetSnapshot.Member member(AdsMeituanOrderDailyMetricRow row) {
        return new PublishedDatasetSnapshot.Member(
                AdsMeituanOrderDailyMetricRow.TABLE,
                AdsMeituanOrderDailyMetricRow.LOGICAL_OBJECT_ID,
                "OBJECT",
                locator(row),
                "sha256:" + row.contentDigest(),
                AdsMeituanOrderDailyMetricRow.schemaDigest(),
                row.contentDigest(),
                1L,
                (long) row.canonicalBytes().length,
                "DORIS",
                AdsMeituanOrderDailyMetricRow.STORAGE_PROFILE_ID);
    }

    private static String locator(AdsMeituanOrderDailyMetricRow row) {
        return "doris://data_platform_poc/" + AdsMeituanOrderDailyMetricRow.TABLE + "/"
                + row.taskId() + "/" + row.attemptId() + "/"
                + row.fencingToken() + "/" + row.claimGeneration();
    }

    private static AdsMeituanOrderDailyMetricRow publishedRow(String taskId, String attemptId) {
        return new AdsMeituanOrderDailyMetricRow(
                taskId, attemptId, 1L, 1L,
                STAT_DATE,
                AdsMeituanOrderDailyMetricRow.METRIC_RULE_VERSION,
                2L, 1L, 1L, 1L,
                AdsMeituanOrderDailyMetricRow.SOURCE_DATASET_ID,
                DWS_RULE, EVIDENCE_DIGEST);
    }

    /**
     * 记录每一次行查询绑定参数的 DataSource。
     *
     * <p>只对「表里确实存在且 Claim 四元组完全匹配」的行返回 1 行；其余返回 0 行 ——
     * 这样「未发布行被查询」会表现为查询次数增加，从而被断言捕获。</p>
     */
    private static final class RecordingDataSource implements DataSource {

        private final List<String> rowQueries = new ArrayList<>();
        private final Map<String, AdsMeituanOrderDailyMetricRow> rowsByClaim = new LinkedHashMap<>();
        private int queriesWithoutClaimIdentity;

        private RecordingDataSource(List<AdsMeituanOrderDailyMetricRow> rows) {
            for (AdsMeituanOrderDailyMetricRow row : rows) {
                rowsByClaim.put(claimOf(row), row);
            }
        }

        private List<String> rowQueries() {
            return List.copyOf(rowQueries);
        }

        private int queriesWithoutClaimIdentity() {
            return queriesWithoutClaimIdentity;
        }

        private static String claimOf(AdsMeituanOrderDailyMetricRow row) {
            return row.taskId() + "|" + row.attemptId() + "|"
                    + row.fencingToken() + "|" + row.claimGeneration();
        }

        @Override
        public Connection getConnection() throws SQLException {
            Connection connection = mock(Connection.class);
            PreparedStatement describe = describeStatement();
            when(connection.prepareStatement(
                    DorisAdsMeituanOrderDailyMetricPhysicalReader.DESCRIBE_SQL)).thenReturn(describe);

            when(connection.prepareStatement(
                    DorisAdsMeituanOrderDailyMetricPhysicalReader.SELECT_SQL))
                    .thenAnswer(invocation -> selectStatement());
            return connection;
        }

        private static PreparedStatement describeStatement() throws SQLException {
            PreparedStatement statement = mock(PreparedStatement.class);
            ResultSet resultSet = mock(ResultSet.class);
            when(statement.executeQuery()).thenReturn(resultSet);

            List<String[]> schema = List.of(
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

            int[] index = {-1};
            when(resultSet.next()).thenAnswer(invocation -> ++index[0] < schema.size());
            when(resultSet.getString("Field")).thenAnswer(invocation -> schema.get(index[0])[0]);
            when(resultSet.getString("Type")).thenAnswer(invocation -> schema.get(index[0])[1]);
            when(resultSet.getString("Null")).thenAnswer(invocation -> schema.get(index[0])[2]);
            when(resultSet.getString("Key")).thenAnswer(invocation -> schema.get(index[0])[3]);
            return statement;
        }

        private PreparedStatement selectStatement() throws SQLException {
            PreparedStatement statement = mock(PreparedStatement.class);
            // 绑定参数先记录到局部，executeQuery 时再按四元组查找物理行。
            String[] bound = new String[4];
            org.mockito.Mockito.doAnswer(invocation -> {
                bound[0] = invocation.getArgument(1);
                return null;
            }).when(statement).setString(eq(1), any());
            org.mockito.Mockito.doAnswer(invocation -> {
                bound[1] = invocation.getArgument(1);
                return null;
            }).when(statement).setString(eq(2), any());
            org.mockito.Mockito.doAnswer(invocation -> {
                bound[2] = String.valueOf(invocation.<Long>getArgument(1));
                return null;
            }).when(statement).setLong(eq(3), org.mockito.ArgumentMatchers.anyLong());
            org.mockito.Mockito.doAnswer(invocation -> {
                bound[3] = String.valueOf(invocation.<Long>getArgument(1));
                return null;
            }).when(statement).setLong(eq(4), org.mockito.ArgumentMatchers.anyLong());
            when(statement.executeQuery()).thenAnswer(invocation -> {
                String claim = bound[0] + "|" + bound[1] + "|" + bound[2] + "|" + bound[3];
                rowQueries.add(claim);
                if (bound[0] == null || bound[1] == null || bound[2] == null || bound[3] == null) {
                    queriesWithoutClaimIdentity++;
                    return emptyResultSet();
                }
                AdsMeituanOrderDailyMetricRow row = rowsByClaim.get(claim);
                return row == null ? emptyResultSet() : singleRowResultSet(row);
            });
            return statement;
        }

        private static ResultSet emptyResultSet() throws SQLException {
            ResultSet resultSet = mock(ResultSet.class);
            when(resultSet.next()).thenReturn(false);
            return resultSet;
        }

        private static ResultSet singleRowResultSet(AdsMeituanOrderDailyMetricRow row) throws SQLException {
            ResultSet resultSet = mock(ResultSet.class);
            boolean[] consumed = {false};
            when(resultSet.next()).thenAnswer(invocation -> !consumed[0] && (consumed[0] = true));
            when(resultSet.getString(eq("task_id"))).thenReturn(row.taskId());
            when(resultSet.getString(eq("attempt_id"))).thenReturn(row.attemptId());
            when(resultSet.getLong(eq("fencing_token"))).thenReturn(row.fencingToken());
            when(resultSet.getLong(eq("claim_generation"))).thenReturn(row.claimGeneration());
            when(resultSet.getString(eq("stat_date"))).thenReturn(row.statDate());
            when(resultSet.getString(eq("metric_rule_version"))).thenReturn(row.metricRuleVersion());
            when(resultSet.getLong(eq("order_count_total"))).thenReturn(row.orderCountTotal());
            when(resultSet.getLong(eq("order_count_business_usable")))
                    .thenReturn(row.orderCountBusinessUsable());
            when(resultSet.getLong(eq("order_count_not_business_usable")))
                    .thenReturn(row.orderCountNotBusinessUsable());
            when(resultSet.getLong(eq("source_dws_row_count"))).thenReturn(row.sourceDwsRowCount());
            when(resultSet.getString(eq("source_dataset_id"))).thenReturn(row.sourceDatasetId());
            when(resultSet.getString(eq("source_aggregate_rule_version")))
                    .thenReturn(row.sourceAggregateRuleVersion());
            when(resultSet.getString(eq("source_dws_evidence_digest")))
                    .thenReturn(row.sourceDwsEvidenceDigest());
            return resultSet;
        }

        @Override
        public Connection getConnection(String username, String password) throws SQLException {
            return getConnection();
        }

        @Override
        public java.io.PrintWriter getLogWriter() {
            return null;
        }

        @Override
        public void setLogWriter(java.io.PrintWriter out) {
            // 测试替身不需要日志输出。
        }

        @Override
        public void setLoginTimeout(int seconds) {
            // 测试替身不建立真实连接。
        }

        @Override
        public int getLoginTimeout() {
            return 0;
        }

        @Override
        public java.util.logging.Logger getParentLogger() {
            return java.util.logging.Logger.getGlobal();
        }

        @Override
        public <T> T unwrap(Class<T> iface) throws SQLException {
            throw new SQLException("not a wrapper");
        }

        @Override
        public boolean isWrapperFor(Class<?> iface) {
            return false;
        }
    }
}
