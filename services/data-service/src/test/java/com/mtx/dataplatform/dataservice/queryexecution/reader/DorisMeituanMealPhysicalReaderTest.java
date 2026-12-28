package com.mtx.dataplatform.dataservice.queryexecution.reader;

import com.mtx.dataplatform.contracts.example.OdsMeituanMealRow;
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
 * 验证出餐 Reader 单行契约、可空 855/969 专属列投影与 Storage Profile 隔离。
 */
class DorisMeituanMealPhysicalReaderTest {

    private static final String LOCATOR =
            "doris://data_platform_poc/ods_meituan_meal/task-1/attempt-1/7/1";
    private static final String DIGEST = "a".repeat(64);

    private static final OdsMeituanMealRow ROW = new OdsMeituanMealRow(
            "task-1", "attempt-1", 7, 1,
            "855", "9000000000000000007", "10001", "2000007",
            "1", "2", null, "2026-12-06T06:43:31Z",
            null, null, "2026-12-06T06:43:32Z",
            "ingestion-record/1/raw-payload", "v1", "application/json", DIGEST);

    @Test
    void readsOneSchemaAndManifestVerifiedRowWithNullReason() throws Exception {
        Fixture fixture = fixture(ROW, true, false, true);

        PhysicalReadResult result = reader(fixture.dataSource()).read(
                plan(member(ROW, LOCATOR)), QueryExecutionDeadline.start(Duration.ofSeconds(8)),
                new QueryCancellationContext());

        assertThat(result.totalRows()).isEqualTo(1);
        Map<String, Object> row = result.rows().getFirst();
        assertThat(row).containsEntry("field.order-id", "9000000000000000007");
        assertThat(row).containsEntry("field.food-done-status", "1");
        assertThat(row).containsEntry("field.not-on-time-reason-type", null);
        assertThat(row.get("field.not-on-time-reason-type")).isNotEqualTo("");

        verify(fixture.connection()).prepareStatement(DorisMeituanMealPhysicalReader.DESCRIBE_SQL);
        verify(fixture.connection()).prepareStatement(DorisMeituanMealPhysicalReader.SELECT_SQL);
        verify(fixture.statement()).setString(1, "task-1");
        verify(fixture.statement()).setQueryTimeout(anyInt());
        verify(fixture.statement()).setMaxRows(2);
    }

    @Test
    void rejectsMissingRow() throws Exception {
        Fixture fixture = fixture(ROW, false, false, true);
        assertViolation(() -> reader(fixture.dataSource()).read(plan(member(ROW, LOCATOR)),
                        QueryExecutionDeadline.start(Duration.ofSeconds(8)), new QueryCancellationContext()),
                "DORIS_ODS_MEITUAN_MEAL_NOT_FOUND");
    }

    @Test
    void rejectsAmbiguousRows() throws Exception {
        Fixture fixture = fixture(ROW, true, true, true);
        assertViolation(() -> reader(fixture.dataSource()).read(plan(member(ROW, LOCATOR)),
                        QueryExecutionDeadline.start(Duration.ofSeconds(8)), new QueryCancellationContext()),
                "DORIS_ODS_MEITUAN_MEAL_RESULT_AMBIGUOUS");
    }

    @Test
    void rejectsLiveSchemaMismatchBeforeSelectingAnyRow() throws Exception {
        Fixture fixture = fixture(ROW, true, false, false);
        assertViolation(() -> reader(fixture.dataSource()).read(plan(member(ROW, LOCATOR)),
                        QueryExecutionDeadline.start(Duration.ofSeconds(8)), new QueryCancellationContext()),
                "DORIS_ODS_MEITUAN_MEAL_SCHEMA_MISMATCH");
        verify(fixture.connection(), never()).prepareStatement(DorisMeituanMealPhysicalReader.SELECT_SQL);
    }

    @Test
    void rejectsLocatorPointingAtOrderTable() throws Exception {
        Fixture fixture = fixture(ROW, true, false, true);
        assertViolation(() -> reader(fixture.dataSource()).read(
                        plan(member(ROW, "doris://data_platform_poc/ods_meituan_order/task-1/attempt-1/7/1")),
                        QueryExecutionDeadline.start(Duration.ofSeconds(8)), new QueryCancellationContext()),
                "DORIS_ODS_MEITUAN_MEAL_PHYSICAL_LOCATOR_INVALID");
        verify(fixture.dataSource(), never()).getConnection();
    }

    @Test
    void rejectsManifestBoundToOrderStorageProfile() throws Exception {
        Fixture fixture = fixture(ROW, true, false, true);
        QueryPlanner.PhysicalMember original = member(ROW, LOCATOR);
        QueryPlanner.PhysicalMember wrongProfile = new QueryPlanner.PhysicalMember(
                original.objectKey(), original.objectKind(), original.physicalLocator(),
                original.physicalObjectVersion(), original.schemaDigest(), original.contentDigest(),
                original.rowCount(), original.byteSize(), "DORIS", "doris-example-meituan-order-v1");

        assertViolation(() -> reader(fixture.dataSource()).read(plan(wrongProfile),
                        QueryExecutionDeadline.start(Duration.ofSeconds(8)), new QueryCancellationContext()),
                "DORIS_ODS_MEITUAN_MEAL_STORAGE_PROFILE_MISMATCH");
    }

    @Test
    void declaresItsOwnStorageProfileOnly() {
        DorisMeituanMealPhysicalReader reader =
                new DorisMeituanMealPhysicalReader(mock(DataSource.class), Duration.ofMillis(250));
        assertThat(reader.storageEngine()).isEqualTo("DORIS");
        assertThat(reader.storageProfileId()).isEqualTo("doris-example-meituan-meal-v1");
    }

    private static void assertViolation(org.assertj.core.api.ThrowableAssert.ThrowingCallable action,
                                       String expectedCode) {
        assertThatThrownBy(action)
                .isInstanceOf(QueryExecutionService.ReaderContractViolationException.class)
                .hasMessageContaining(expectedCode);
    }

    private static DorisMeituanMealPhysicalReader reader(DataSource dataSource) {
        return new DorisMeituanMealPhysicalReader(dataSource, Duration.ofMillis(250));
    }

    private static QueryPlanner.PhysicalMember member(OdsMeituanMealRow row, String locator) {
        return new QueryPlanner.PhysicalMember(
                OdsMeituanMealRow.TABLE, "OBJECT", locator,
                "sha256:" + row.contentDigest(), OdsMeituanMealRow.schemaDigest(), row.contentDigest(),
                1L, (long) row.canonicalBytes().length,
                "DORIS", OdsMeituanMealRow.STORAGE_PROFILE_ID);
    }

    private static QueryPlanner.LogicalQueryPlan plan(QueryPlanner.PhysicalMember member) {
        return new QueryPlanner.LogicalQueryPlan(
                "meituan-meals.search", "v1", "dataset.example.meituan-meal",
                "version-1", "publication-1",
                1, "manifest-1", "a".repeat(64), "2",
                com.mtx.dataplatform.contracts.example.OdsMeituanMealReadModel.datasetReadContract().identity(),
                com.mtx.dataplatform.contracts.QueryDefinitionDigestCalculator.PROFILE, "c".repeat(64),
                new com.mtx.dataplatform.contracts.QueryDefinition.PagePolicy(10, 100),
                new com.mtx.dataplatform.contracts.QueryDefinition.ExecutionLimits(100, 10_000, 1, 0),
                OdsMeituanMealRow.LOGICAL_OBJECT_ID, OdsMeituanMealRow.TABLE,
                List.of(member),
                List.of(
                        new QueryPlanner.FieldBinding("field.order-id", "order_id"),
                        new QueryPlanner.FieldBinding("field.food-done-status", "food_done_status"),
                        new QueryPlanner.FieldBinding("field.not-on-time-reason-type", "not_on_time_reason_type")),
                List.of(), List.of(), Map.of(), 1, 10);
    }

    private static Fixture fixture(OdsMeituanMealRow row, boolean found, boolean ambiguous,
                                   boolean schemaMatches) throws SQLException {
        DataSource dataSource = mock(DataSource.class);
        Connection connection = mock(Connection.class);
        PreparedStatement describe = mock(PreparedStatement.class);
        PreparedStatement select = mock(PreparedStatement.class);
        ResultSet schemaRows = mock(ResultSet.class);
        ResultSet rowRows = mock(ResultSet.class);

        when(dataSource.getConnection()).thenReturn(connection);
        when(connection.prepareStatement(DorisMeituanMealPhysicalReader.DESCRIBE_SQL)).thenReturn(describe);
        when(connection.prepareStatement(DorisMeituanMealPhysicalReader.SELECT_SQL)).thenReturn(select);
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
        when(rowRows.getString(eq("poi_code"))).thenReturn(row.poiCode());
        when(rowRows.getString(eq("food_done_status"))).thenReturn(row.foodDoneStatus());
        when(rowRows.getString(eq("on_time_status"))).thenReturn(row.onTimeStatus());
        when(rowRows.getString(eq("not_on_time_reason_type"))).thenReturn(row.notOnTimeReasonType());
        when(rowRows.getString(eq("meal_updated_at"))).thenReturn(row.mealUpdatedAt());
        when(rowRows.getString(eq("raw_source"))).thenReturn(row.rawSource());
        when(rowRows.getString(eq("wm_order_id_view"))).thenReturn(row.wmOrderIdView());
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
                new String[]{"poi_code", "varchar(64)", "No", "false"},
                new String[]{"food_done_status", "varchar(16)", "Yes", "false"},
                new String[]{"on_time_status", "varchar(16)", "Yes", "false"},
                new String[]{"not_on_time_reason_type", "varchar(32)", "Yes", "false"},
                new String[]{"meal_updated_at", "varchar(32)", "Yes", "false"},
                new String[]{"raw_source", "varchar(16)", "Yes", "false"},
                new String[]{"wm_order_id_view", "varchar(128)", "Yes", "false"},
                new String[]{"source_event_at", "varchar(32)", "No", "false"},
                new String[]{"input_ref", "varchar(512)", "No", "false"},
                new String[]{"input_version", "varchar(256)", "No", "false"},
                new String[]{"input_content_type", "varchar(128)", "No", "false"},
                new String[]{"raw_payload_sha256", "char(64)", "No", "false"});
    }

    private static List<String[]> mismatchedSchema() {
        List<String[]> schema = new java.util.ArrayList<>(expectedSchema());
        schema.set(10, new String[]{"not_on_time_reason_type", "varchar(32)", "No", "false"});
        return schema;
    }

    private record Fixture(DataSource dataSource, Connection connection, PreparedStatement statement) { }
}
