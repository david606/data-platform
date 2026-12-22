package com.mtx.dataplatform.dataservice.queryexecution.reader;

import com.mtx.dataplatform.contracts.example.OdsMeituanOrderRow;
import com.mtx.dataplatform.dataservice.queryexecution.QueryCancellationContext;
import com.mtx.dataplatform.dataservice.queryexecution.QueryExecutionDeadline;
import com.mtx.dataplatform.dataservice.queryexecution.QueryExecutionService;
import com.mtx.dataplatform.dataservice.queryexecution.QueryPlanner;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.math.BigDecimal;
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
 * 验证美团订单物理 Reader 的 Schema 核验、Manifest 证据核验、可空列处理与路由隔离。
 *
 * <p>Mock JDBC，不连接 Doris；与真实 Doris 集成测试严格区分。</p>
 *
 * <p>本类最关键的一条：<b>可空列为 NULL 时，投影必须返回 {@code null} 而不是抛 NPE</b>。
 * 既有两条 POC Reader 使用 {@code Map.copyOf}，遇到 null 会抛 NPE；本 Reader 必须避免该写法。</p>
 */
class DorisMeituanOrderPhysicalReaderTest {

    private static final String LOCATOR =
            "doris://data_platform_poc/ods_meituan_order/task-1/attempt-1/7/1";
    private static final String DIGEST = "a".repeat(64);

    /** 所有可空列都为 NULL 的行：来源未提供这些事实。 */
    private static final OdsMeituanOrderRow ROW = new OdsMeituanOrderRow(
            "task-1", "attempt-1", 7, 1,
            "441", "9000000000000000001", "10001", "2000001", null,
            "2", "2", "17.25", "33.45", "3.70",
            null, null, null, null, 4,
            "2026-12-06T06:43:23Z", "2026-12-06T06:43:35Z", null,
            "ingestion-record/1/raw-payload", "v1", "application/json", DIGEST);

    @Test
    void readsOneSchemaAndManifestVerifiedRowWithNullProjections() throws Exception {
        Fixture fixture = fixture(ROW, true, false, true);

        PhysicalReadResult result = reader(fixture.dataSource()).read(
                plan(member(ROW, LOCATOR)), QueryExecutionDeadline.start(Duration.ofSeconds(8)),
                new QueryCancellationContext());

        assertThat(result.totalRows()).isEqualTo(1);
        Map<String, Object> row = result.rows().getFirst();

        // 可空列为 NULL 时必须是 null，不得抛 NPE，也不得变成 0 / ""。
        // 投影键是逻辑字段 ID（field.*），不是物理列名。
        assertThat(row).containsEntry("field.poi-name", null);
        assertThat(row).containsEntry("field.online-payment-cent", null);
        assertThat(row).containsEntry("field.poi-receive-cent", null);
        assertThat(row).containsEntry("field.source-updated-at", null);

        // 非空字段正常投影；金额必须是 BigDecimal 以匹配契约的 DECIMAL 声明。
        assertThat(row).containsEntry("field.order-id", "9000000000000000001");
        assertThat(row).containsEntry("field.total-amount-yuan", new BigDecimal("17.25"));
        assertThat(row).containsEntry("field.item-count", 4);

        verify(fixture.connection()).prepareStatement(DorisMeituanOrderPhysicalReader.DESCRIBE_SQL);
        verify(fixture.connection()).prepareStatement(DorisMeituanOrderPhysicalReader.SELECT_SQL);
        verify(fixture.statement()).setString(1, "task-1");
        verify(fixture.statement()).setString(2, "attempt-1");
        verify(fixture.statement()).setLong(3, 7L);
        verify(fixture.statement()).setLong(4, 1L);
        verify(fixture.statement()).setQueryTimeout(anyInt());
        verify(fixture.statement()).setMaxRows(2);
    }

    @Test
    void rejectsMissingRow() throws Exception {
        Fixture fixture = fixture(ROW, false, false, true);
        assertViolation(() -> reader(fixture.dataSource()).read(plan(member(ROW, LOCATOR)),
                        QueryExecutionDeadline.start(Duration.ofSeconds(8)), new QueryCancellationContext()),
                "DORIS_ODS_MEITUAN_ORDER_NOT_FOUND");
    }

    @Test
    void rejectsAmbiguousRows() throws Exception {
        Fixture fixture = fixture(ROW, true, true, true);
        assertViolation(() -> reader(fixture.dataSource()).read(plan(member(ROW, LOCATOR)),
                        QueryExecutionDeadline.start(Duration.ofSeconds(8)), new QueryCancellationContext()),
                "DORIS_ODS_MEITUAN_ORDER_RESULT_AMBIGUOUS");
    }

    @Test
    void rejectsLiveSchemaMismatchBeforeSelectingAnyRow() throws Exception {
        Fixture fixture = fixture(ROW, true, false, false);
        assertViolation(() -> reader(fixture.dataSource()).read(plan(member(ROW, LOCATOR)),
                        QueryExecutionDeadline.start(Duration.ofSeconds(8)), new QueryCancellationContext()),
                "DORIS_ODS_MEITUAN_ORDER_SCHEMA_MISMATCH");
        verify(fixture.connection(), never()).prepareStatement(DorisMeituanOrderPhysicalReader.SELECT_SQL);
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
                "DORIS_ODS_MEITUAN_ORDER_PHYSICAL_OBJECT_VERSION_MISMATCH");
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
                "DORIS_ODS_MEITUAN_ORDER_CONTENT_DIGEST_MISMATCH");
    }

    @Test
    void rejectsLocatorPointingAtAnotherDatabaseOrTable() throws Exception {
        Fixture fixture = fixture(ROW, true, false, true);
        assertViolation(() -> reader(fixture.dataSource()).read(
                        plan(member(ROW, "doris://trade_warehouse/ods_meituan_order/task-1/attempt-1/7/1")),
                        QueryExecutionDeadline.start(Duration.ofSeconds(8)), new QueryCancellationContext()),
                "DORIS_ODS_MEITUAN_ORDER_PHYSICAL_LOCATOR_INVALID");

        // 表名正确但指向 POC 表也必须拒绝：三条链路不能互相读取。
        assertViolation(() -> reader(fixture.dataSource()).read(
                        plan(member(ROW, "doris://data_platform_poc/ods_order_poc/task-1/attempt-1/7/1")),
                        QueryExecutionDeadline.start(Duration.ofSeconds(8)), new QueryCancellationContext()),
                "DORIS_ODS_MEITUAN_ORDER_PHYSICAL_LOCATOR_INVALID");
        verify(fixture.dataSource(), never()).getConnection();
    }

    @Test
    void rejectsManifestBoundToAnotherStorageProfile() throws Exception {
        Fixture fixture = fixture(ROW, true, false, true);
        QueryPlanner.PhysicalMember original = member(ROW, LOCATOR);
        QueryPlanner.PhysicalMember wrongProfile = new QueryPlanner.PhysicalMember(
                original.objectKey(), original.objectKind(), original.physicalLocator(),
                original.physicalObjectVersion(), original.schemaDigest(), original.contentDigest(),
                original.rowCount(), original.byteSize(), "DORIS", "doris-ods-payment-poc-v1");

        assertViolation(() -> reader(fixture.dataSource()).read(plan(wrongProfile),
                        QueryExecutionDeadline.start(Duration.ofSeconds(8)), new QueryCancellationContext()),
                "DORIS_ODS_MEITUAN_ORDER_STORAGE_PROFILE_MISMATCH");
        verify(fixture.dataSource(), never()).getConnection();
    }

    @Test
    void declaresItsOwnStorageProfileOnly() {
        DorisMeituanOrderPhysicalReader reader =
                new DorisMeituanOrderPhysicalReader(mock(DataSource.class), Duration.ofMillis(250));

        assertThat(reader.storageEngine()).isEqualTo("DORIS");
        assertThat(reader.storageProfileId()).isEqualTo("doris-example-meituan-order-v1");
        assertThat(reader.storageProfileId()).isNotEqualTo(OdsMeituanOrderRow.TABLE);
    }

    // ---------------------------------------------------------------- fixtures

    private static void assertViolation(org.assertj.core.api.ThrowableAssert.ThrowingCallable action,
                                       String expectedCode) {
        assertThatThrownBy(action)
                .isInstanceOf(QueryExecutionService.ReaderContractViolationException.class)
                .hasMessageContaining(expectedCode);
    }

    private static DorisMeituanOrderPhysicalReader reader(DataSource dataSource) {
        return new DorisMeituanOrderPhysicalReader(dataSource, Duration.ofMillis(250));
    }

    private static QueryPlanner.PhysicalMember member(OdsMeituanOrderRow row, String locator) {
        return new QueryPlanner.PhysicalMember(
                OdsMeituanOrderRow.TABLE, "OBJECT", locator,
                "sha256:" + row.contentDigest(), OdsMeituanOrderRow.schemaDigest(), row.contentDigest(),
                1L, (long) row.canonicalBytes().length,
                "DORIS", OdsMeituanOrderRow.STORAGE_PROFILE_ID);
    }

    private static QueryPlanner.LogicalQueryPlan plan(QueryPlanner.PhysicalMember member) {
        return new QueryPlanner.LogicalQueryPlan(
                "meituan-orders.search", "v1", "dataset.example.meituan-order", "version-1", "publication-1",
                1, "manifest-1", "a".repeat(64), "2",
                com.mtx.dataplatform.contracts.example.OdsMeituanOrderReadModel.datasetReadContract().identity(),
                com.mtx.dataplatform.contracts.QueryDefinitionDigestCalculator.PROFILE, "c".repeat(64),
                new com.mtx.dataplatform.contracts.QueryDefinition.PagePolicy(10, 100),
                new com.mtx.dataplatform.contracts.QueryDefinition.ExecutionLimits(100, 10_000, 1, 0),
                OdsMeituanOrderRow.LOGICAL_OBJECT_ID, OdsMeituanOrderRow.TABLE,
                List.of(member),
                List.of(
                        new QueryPlanner.FieldBinding("field.order-id", "order_id"),
                        new QueryPlanner.FieldBinding("field.poi-name", "poi_name"),
                        new QueryPlanner.FieldBinding("field.online-payment-cent", "online_payment_cent"),
                        new QueryPlanner.FieldBinding("field.poi-receive-cent", "poi_receive_cent"),
                        new QueryPlanner.FieldBinding("field.total-amount-yuan", "total_amount_yuan"),
                        new QueryPlanner.FieldBinding("field.item-count", "item_count"),
                        new QueryPlanner.FieldBinding("field.source-updated-at", "source_updated_at")),
                List.of(), List.of(), Map.of(), 1, 10);
    }

    private static Fixture fixture(OdsMeituanOrderRow row, boolean found, boolean ambiguous, boolean schemaMatches)
            throws SQLException {
        DataSource dataSource = mock(DataSource.class);
        Connection connection = mock(Connection.class);
        PreparedStatement describe = mock(PreparedStatement.class);
        PreparedStatement select = mock(PreparedStatement.class);
        ResultSet schemaRows = mock(ResultSet.class);
        ResultSet rowRows = mock(ResultSet.class);

        when(dataSource.getConnection()).thenReturn(connection);
        when(connection.prepareStatement(DorisMeituanOrderPhysicalReader.DESCRIBE_SQL)).thenReturn(describe);
        when(connection.prepareStatement(DorisMeituanOrderPhysicalReader.SELECT_SQL)).thenReturn(select);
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
        when(rowRows.getString(eq("poi_name"))).thenReturn(row.poiName());
        when(rowRows.getString(eq("raw_status"))).thenReturn(row.rawStatus());
        when(rowRows.getString(eq("raw_pay_type"))).thenReturn(row.rawPayType());
        when(rowRows.getString(eq("total_amount_yuan"))).thenReturn(row.totalAmountYuan());
        when(rowRows.getString(eq("original_amount_yuan"))).thenReturn(row.originalAmountYuan());
        when(rowRows.getString(eq("shipping_fee_yuan"))).thenReturn(row.shippingFeeYuan());
        when(rowRows.getObject(eq("online_payment_cent"), eq(Long.class))).thenReturn(row.onlinePaymentCent());
        when(rowRows.getObject(eq("poi_receive_cent"), eq(Long.class))).thenReturn(row.poiReceiveCent());
        when(rowRows.getObject(eq("logistics_fee_cent"), eq(Long.class))).thenReturn(row.logisticsFeeCent());
        when(rowRows.getObject(eq("platform_service_fee_cent"), eq(Long.class)))
                .thenReturn(row.platformServiceFeeCent());
        when(rowRows.getInt(eq("item_count"))).thenReturn(row.itemCount());
        when(rowRows.getString(eq("order_created_at"))).thenReturn(row.orderCreatedAt());
        when(rowRows.getString(eq("source_event_at"))).thenReturn(row.sourceEventAt());
        when(rowRows.getString(eq("source_updated_at"))).thenReturn(row.sourceUpdatedAt());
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
                new String[]{"poi_name", "varchar(256)", "Yes", "false"},
                new String[]{"raw_status", "varchar(16)", "No", "false"},
                new String[]{"raw_pay_type", "varchar(16)", "No", "false"},
                new String[]{"total_amount_yuan", "decimal(18,2)", "No", "false"},
                new String[]{"original_amount_yuan", "decimal(18,2)", "No", "false"},
                new String[]{"shipping_fee_yuan", "decimal(18,2)", "No", "false"},
                new String[]{"online_payment_cent", "bigint", "Yes", "false"},
                new String[]{"poi_receive_cent", "bigint", "Yes", "false"},
                new String[]{"logistics_fee_cent", "bigint", "Yes", "false"},
                new String[]{"platform_service_fee_cent", "bigint", "Yes", "false"},
                new String[]{"item_count", "int", "No", "false"},
                new String[]{"order_created_at", "varchar(32)", "No", "false"},
                new String[]{"source_event_at", "varchar(32)", "No", "false"},
                new String[]{"source_updated_at", "varchar(32)", "Yes", "false"},
                new String[]{"input_ref", "varchar(512)", "No", "false"},
                new String[]{"input_version", "varchar(256)", "No", "false"},
                new String[]{"input_content_type", "varchar(128)", "No", "false"},
                new String[]{"raw_payload_sha256", "char(64)", "No", "false"});
    }

    private static List<String[]> mismatchedSchema() {
        List<String[]> schema = new java.util.ArrayList<>(expectedSchema());
        // 模拟物理表把可空列建成 NOT NULL：Reader 必须拒绝而不是继续读。
        schema.set(8, new String[]{"poi_name", "varchar(256)", "No", "false"});
        return schema;
    }

    private record Fixture(DataSource dataSource, Connection connection, PreparedStatement statement) { }
}
