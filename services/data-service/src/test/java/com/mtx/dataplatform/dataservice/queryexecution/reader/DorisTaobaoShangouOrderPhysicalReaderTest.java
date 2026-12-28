package com.mtx.dataplatform.dataservice.queryexecution.reader;

import com.mtx.dataplatform.contracts.example.OdsTaobaoShangouOrderRow;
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
 * 验证淘宝 217 Reader 单行契约、可空 shop_id 投影与 Storage Profile 隔离。
 */
class DorisTaobaoShangouOrderPhysicalReaderTest {

    private static final String LOCATOR =
            "doris://data_platform_poc/ods_taobao_shangou_order/task-1/attempt-1/7/1";
    private static final String DIGEST = "a".repeat(64);

    private static final OdsTaobaoShangouOrderRow ROW = new OdsTaobaoShangouOrderRow(
            "task-1", "attempt-1", 7, 1,
            "217", "8097180360010136914", "10001", null, "third-217",
            "1970-01-01T00:16:40Z",
            "ingestion-record/1/raw-payload", "v1", "application/json", DIGEST);

    @Test
    void readsOneSchemaAndManifestVerifiedRowWithNullShop() throws Exception {
        Fixture fixture = fixture(ROW, true, false, true);

        PhysicalReadResult result = reader(fixture.dataSource()).read(
                plan(member(ROW, LOCATOR)), QueryExecutionDeadline.start(Duration.ofSeconds(8)),
                new QueryCancellationContext());

        assertThat(result.totalRows()).isEqualTo(1);
        Map<String, Object> row = result.rows().getFirst();
        assertThat(row).containsEntry("field.order-id", "8097180360010136914");
        assertThat(row).containsEntry("field.callback-type", "217");
        assertThat(row).containsEntry("field.shop-id", null);
        assertThat(row.get("field.shop-id")).isNotEqualTo("");

        verify(fixture.connection()).prepareStatement(DorisTaobaoShangouOrderPhysicalReader.DESCRIBE_SQL);
        verify(fixture.connection()).prepareStatement(DorisTaobaoShangouOrderPhysicalReader.SELECT_SQL);
        verify(fixture.statement()).setString(1, "task-1");
        verify(fixture.statement()).setQueryTimeout(anyInt());
        verify(fixture.statement()).setMaxRows(2);
    }

    @Test
    void rejectsMissingRow() throws Exception {
        Fixture fixture = fixture(ROW, false, false, true);
        assertViolation(() -> reader(fixture.dataSource()).read(plan(member(ROW, LOCATOR)),
                        QueryExecutionDeadline.start(Duration.ofSeconds(8)), new QueryCancellationContext()),
                "DORIS_ODS_TAOBAO_SHANGOU_ORDER_NOT_FOUND");
    }

    @Test
    void rejectsAmbiguousRows() throws Exception {
        Fixture fixture = fixture(ROW, true, true, true);
        assertViolation(() -> reader(fixture.dataSource()).read(plan(member(ROW, LOCATOR)),
                        QueryExecutionDeadline.start(Duration.ofSeconds(8)), new QueryCancellationContext()),
                "DORIS_ODS_TAOBAO_SHANGOU_ORDER_RESULT_AMBIGUOUS");
    }

    @Test
    void rejectsLiveSchemaMismatchBeforeSelectingAnyRow() throws Exception {
        Fixture fixture = fixture(ROW, true, false, false);
        assertViolation(() -> reader(fixture.dataSource()).read(plan(member(ROW, LOCATOR)),
                        QueryExecutionDeadline.start(Duration.ofSeconds(8)), new QueryCancellationContext()),
                "DORIS_ODS_TAOBAO_SHANGOU_ORDER_SCHEMA_MISMATCH");
        verify(fixture.connection(), never()).prepareStatement(
                DorisTaobaoShangouOrderPhysicalReader.SELECT_SQL);
    }

    @Test
    void rejectsLocatorPointingAtMeituanOrderTable() throws Exception {
        Fixture fixture = fixture(ROW, true, false, true);
        assertViolation(() -> reader(fixture.dataSource()).read(
                        plan(member(ROW, "doris://data_platform_poc/ods_meituan_order/task-1/attempt-1/7/1")),
                        QueryExecutionDeadline.start(Duration.ofSeconds(8)), new QueryCancellationContext()),
                "DORIS_ODS_TAOBAO_SHANGOU_ORDER_PHYSICAL_LOCATOR_INVALID");
        verify(fixture.dataSource(), never()).getConnection();
    }

    @Test
    void rejectsManifestBoundToMeituanStorageProfile() throws Exception {
        Fixture fixture = fixture(ROW, true, false, true);
        QueryPlanner.PhysicalMember original = member(ROW, LOCATOR);
        QueryPlanner.PhysicalMember wrongProfile = new QueryPlanner.PhysicalMember(
                original.objectKey(), original.objectKind(), original.physicalLocator(),
                original.physicalObjectVersion(), original.schemaDigest(), original.contentDigest(),
                original.rowCount(), original.byteSize(), "DORIS", "doris-example-meituan-order-v1");

        assertViolation(() -> reader(fixture.dataSource()).read(plan(wrongProfile),
                        QueryExecutionDeadline.start(Duration.ofSeconds(8)), new QueryCancellationContext()),
                "DORIS_ODS_TAOBAO_SHANGOU_ORDER_STORAGE_PROFILE_MISMATCH");
    }

    @Test
    void declaresItsOwnStorageProfileOnly() {
        DorisTaobaoShangouOrderPhysicalReader reader =
                new DorisTaobaoShangouOrderPhysicalReader(mock(DataSource.class), Duration.ofMillis(250));
        assertThat(reader.storageEngine()).isEqualTo("DORIS");
        assertThat(reader.storageProfileId()).isEqualTo("doris-example-taobao-shangou-order-v1");
    }

    private static void assertViolation(org.assertj.core.api.ThrowableAssert.ThrowingCallable action,
                                       String expectedCode) {
        assertThatThrownBy(action)
                .isInstanceOf(QueryExecutionService.ReaderContractViolationException.class)
                .hasMessageContaining(expectedCode);
    }

    private static DorisTaobaoShangouOrderPhysicalReader reader(DataSource dataSource) {
        return new DorisTaobaoShangouOrderPhysicalReader(dataSource, Duration.ofMillis(250));
    }

    private static QueryPlanner.PhysicalMember member(OdsTaobaoShangouOrderRow row, String locator) {
        return new QueryPlanner.PhysicalMember(
                OdsTaobaoShangouOrderRow.TABLE, "OBJECT", locator,
                "sha256:" + row.contentDigest(), OdsTaobaoShangouOrderRow.schemaDigest(),
                row.contentDigest(),
                1L, (long) row.canonicalBytes().length,
                "DORIS", OdsTaobaoShangouOrderRow.STORAGE_PROFILE_ID);
    }

    private static QueryPlanner.LogicalQueryPlan plan(QueryPlanner.PhysicalMember member) {
        return new QueryPlanner.LogicalQueryPlan(
                "taobao-shangou-orders.search", "v1", "dataset.example.taobao-shangou-order",
                "version-1", "publication-1",
                1, "manifest-1", "a".repeat(64), "2",
                com.mtx.dataplatform.contracts.example.OdsTaobaoShangouOrderReadModel
                        .datasetReadContract().identity(),
                com.mtx.dataplatform.contracts.QueryDefinitionDigestCalculator.PROFILE, "c".repeat(64),
                new com.mtx.dataplatform.contracts.QueryDefinition.PagePolicy(10, 100),
                new com.mtx.dataplatform.contracts.QueryDefinition.ExecutionLimits(100, 10_000, 1, 0),
                OdsTaobaoShangouOrderRow.LOGICAL_OBJECT_ID, OdsTaobaoShangouOrderRow.TABLE,
                List.of(member),
                List.of(
                        new QueryPlanner.FieldBinding("field.order-id", "order_id"),
                        new QueryPlanner.FieldBinding("field.callback-type", "callback_type"),
                        new QueryPlanner.FieldBinding("field.shop-id", "shop_id")),
                List.of(), List.of(), Map.of(), 1, 10);
    }

    private static Fixture fixture(OdsTaobaoShangouOrderRow row, boolean found, boolean ambiguous,
                                   boolean schemaMatches) throws SQLException {
        DataSource dataSource = mock(DataSource.class);
        Connection connection = mock(Connection.class);
        PreparedStatement describe = mock(PreparedStatement.class);
        PreparedStatement select = mock(PreparedStatement.class);
        ResultSet schemaRows = mock(ResultSet.class);
        ResultSet rowRows = mock(ResultSet.class);

        when(dataSource.getConnection()).thenReturn(connection);
        when(connection.prepareStatement(DorisTaobaoShangouOrderPhysicalReader.DESCRIBE_SQL))
                .thenReturn(describe);
        when(connection.prepareStatement(DorisTaobaoShangouOrderPhysicalReader.SELECT_SQL))
                .thenReturn(select);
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
        when(rowRows.getString(eq("callback_type"))).thenReturn(row.callbackType());
        when(rowRows.getString(eq("order_id"))).thenReturn(row.orderId());
        when(rowRows.getString(eq("source_app_id"))).thenReturn(row.sourceAppId());
        when(rowRows.getString(eq("shop_id"))).thenReturn(row.shopId());
        when(rowRows.getString(eq("request_id"))).thenReturn(row.requestId());
        when(rowRows.getString(eq("source_event_at"))).thenReturn(row.sourceEventAt());
        when(rowRows.getString(eq("input_ref"))).thenReturn(row.inputRef());
        when(rowRows.getString(eq("input_version"))).thenReturn(row.inputVersion());
        when(rowRows.getString(eq("input_content_type"))).thenReturn(row.inputContentType());
        when(rowRows.getString(eq("raw_payload_sha256"))).thenReturn(row.rawPayloadSha256());

        return new Fixture(dataSource, connection, select);
    }

    private static List<String[]> expectedSchema() {
        return List.of(
                new String[]{"task_id", "varchar(128)", "No", "true"},
                new String[]{"attempt_id", "varchar(128)", "No", "true"},
                new String[]{"fencing_token", "bigint", "No", "true"},
                new String[]{"claim_generation", "bigint", "No", "true"},
                new String[]{"callback_type", "varchar(16)", "No", "false"},
                new String[]{"order_id", "varchar(128)", "No", "false"},
                new String[]{"source_app_id", "varchar(64)", "No", "false"},
                new String[]{"shop_id", "varchar(64)", "Yes", "false"},
                new String[]{"request_id", "varchar(128)", "No", "false"},
                new String[]{"source_event_at", "varchar(32)", "No", "false"},
                new String[]{"input_ref", "varchar(512)", "No", "false"},
                new String[]{"input_version", "varchar(256)", "No", "false"},
                new String[]{"input_content_type", "varchar(128)", "No", "false"},
                new String[]{"raw_payload_sha256", "char(64)", "No", "false"});
    }

    private static List<String[]> mismatchedSchema() {
        List<String[]> schema = new java.util.ArrayList<>(expectedSchema());
        schema.set(7, new String[]{"shop_id", "varchar(64)", "No", "false"});
        return schema;
    }

    private record Fixture(DataSource dataSource, Connection connection, PreparedStatement statement) { }
}
