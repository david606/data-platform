package com.mtx.dataplatform.dataservice.queryexecution.reader;

import com.mtx.dataplatform.contracts.poc.OdsPaymentPocRow;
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
import java.util.LinkedHashMap;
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
 * 验证支付观察物理 Reader 的 Schema 核验、Manifest 证据核验与路由隔离。
 *
 * <p>Mock JDBC，不连接 Doris；与真实 Doris 集成测试严格区分。</p>
 */
class DorisOdsPaymentPhysicalReaderTest {

    private static final String LOCATOR =
            "doris://data_platform_poc/ods_payment_poc/task-1/attempt-1/7/1";
    private static final OdsPaymentPocRow ROW = new OdsPaymentPocRow(
            "task-1", "attempt-1", 7, 1,
            "ORDER-PAY-1", "ONLINE", "12.50", "CNY",
            "ingestion-record/pay-1/raw-payload", "sha256:input-version", "application/json",
            "a".repeat(64));

    @Test
    void readsOneSchemaAndManifestVerifiedPaymentRow() throws Exception {
        Fixture fixture = fixture(ROW, true, false, true);

        PhysicalReadResult result = reader(fixture.dataSource()).read(
                plan(member(ROW, LOCATOR)), QueryExecutionDeadline.start(Duration.ofSeconds(8)),
                new QueryCancellationContext());

        assertThat(result.totalRows()).isEqualTo(1);
        assertThat(result.rows()).containsExactly(Map.of(
                "field.order-id", "ORDER-PAY-1",
                "field.pay-type", "ONLINE",
                "field.amount", new java.math.BigDecimal("12.50"),
                "field.currency", "CNY"));
        verify(fixture.connection()).prepareStatement(DorisOdsPaymentPhysicalReader.DESCRIBE_SQL);
        verify(fixture.connection()).prepareStatement(DorisOdsPaymentPhysicalReader.SELECT_SQL);
        verify(fixture.statement()).setString(1, "task-1");
        verify(fixture.statement()).setString(2, "attempt-1");
        verify(fixture.statement()).setLong(3, 7L);
        verify(fixture.statement()).setLong(4, 1L);
        verify(fixture.statement()).setQueryTimeout(anyInt());
        verify(fixture.statement()).setMaxRows(2);
    }

    @Test
    void rejectsMissingPaymentRow() throws Exception {
        Fixture fixture = fixture(ROW, false, false, true);
        assertViolation(() -> reader(fixture.dataSource()).read(plan(member(ROW, LOCATOR)),
                        QueryExecutionDeadline.start(Duration.ofSeconds(8)), new QueryCancellationContext()),
                "DORIS_ODS_PAYMENT_NOT_FOUND");
    }

    @Test
    void rejectsAmbiguousPaymentRows() throws Exception {
        Fixture fixture = fixture(ROW, true, true, true);
        assertViolation(() -> reader(fixture.dataSource()).read(plan(member(ROW, LOCATOR)),
                        QueryExecutionDeadline.start(Duration.ofSeconds(8)), new QueryCancellationContext()),
                "DORIS_ODS_PAYMENT_RESULT_AMBIGUOUS");
    }

    @Test
    void rejectsLiveSchemaMismatchBeforeSelectingAnyRow() throws Exception {
        Fixture fixture = fixture(ROW, true, false, false);
        assertViolation(() -> reader(fixture.dataSource()).read(plan(member(ROW, LOCATOR)),
                        QueryExecutionDeadline.start(Duration.ofSeconds(8)), new QueryCancellationContext()),
                "DORIS_ODS_PAYMENT_SCHEMA_MISMATCH");
        verify(fixture.connection(), never()).prepareStatement(DorisOdsPaymentPhysicalReader.SELECT_SQL);
    }

    @Test
    void rejectsManifestObjectVersionMismatchBeforeReturningRow() throws Exception {
        Fixture fixture = fixture(ROW, true, false, true);
        QueryPlanner.PhysicalMember original = member(ROW, LOCATOR);
        // 内容摘要仍与物理行一致，但 Manifest 声明的对象版本被替换 → 必须拒绝。
        QueryPlanner.PhysicalMember invalid = new QueryPlanner.PhysicalMember(
                original.objectKey(), original.objectKind(), original.physicalLocator(),
                "sha256:" + "0".repeat(64), original.schemaDigest(), original.contentDigest(),
                original.rowCount(), original.byteSize(),
                original.storageEngine(), original.storageProfileId());

        assertViolation(() -> reader(fixture.dataSource()).read(plan(invalid),
                        QueryExecutionDeadline.start(Duration.ofSeconds(8)), new QueryCancellationContext()),
                "DORIS_ODS_PAYMENT_PHYSICAL_OBJECT_VERSION_MISMATCH");
    }

    @Test
    void rejectsManifestContentDigestMismatchBeforeReturningRow() throws Exception {
        Fixture fixture = fixture(ROW, true, false, true);
        // 对象版本与物理行一致，但 Manifest 的 Content Digest 被替换 → 必须拒绝。
        QueryPlanner.PhysicalMember original = member(ROW, LOCATOR);
        QueryPlanner.PhysicalMember invalid = new QueryPlanner.PhysicalMember(
                original.objectKey(), original.objectKind(), original.physicalLocator(),
                original.physicalObjectVersion(), original.schemaDigest(), "0".repeat(64),
                original.rowCount(), original.byteSize(),
                original.storageEngine(), original.storageProfileId());

        assertViolation(() -> reader(fixture.dataSource()).read(plan(invalid),
                        QueryExecutionDeadline.start(Duration.ofSeconds(8)), new QueryCancellationContext()),
                "DORIS_ODS_PAYMENT_CONTENT_DIGEST_MISMATCH");
    }

    @Test
    void rejectsLocatorPointingAtAnotherDatabaseOrTable() throws Exception {
        Fixture fixture = fixture(ROW, true, false, true);
        assertViolation(() -> reader(fixture.dataSource()).read(
                        plan(member(ROW, "doris://trade_warehouse/ods_payment_poc/task-1/attempt-1/7/1")),
                        QueryExecutionDeadline.start(Duration.ofSeconds(8)), new QueryCancellationContext()),
                "DORIS_ODS_PAYMENT_PHYSICAL_LOCATOR_INVALID");

        // 即使表名正确，只要指向 ODS Order 表也必须拒绝：两条链路不能互相读取。
        assertViolation(() -> reader(fixture.dataSource()).read(
                        plan(member(ROW, "doris://data_platform_poc/ods_order_poc/task-1/attempt-1/7/1")),
                        QueryExecutionDeadline.start(Duration.ofSeconds(8)), new QueryCancellationContext()),
                "DORIS_ODS_PAYMENT_PHYSICAL_LOCATOR_INVALID");
        verify(fixture.dataSource(), never()).getConnection();
    }

    @Test
    void rejectsManifestBoundToAnotherStorageProfile() throws Exception {
        Fixture fixture = fixture(ROW, true, false, true);
        QueryPlanner.PhysicalMember original = member(ROW, LOCATOR);
        QueryPlanner.PhysicalMember wrongProfile = new QueryPlanner.PhysicalMember(
                original.objectKey(), original.objectKind(), original.physicalLocator(),
                original.physicalObjectVersion(), original.schemaDigest(), original.contentDigest(),
                original.rowCount(), original.byteSize(), "DORIS", "doris-ods-order-poc-v1");

        assertViolation(() -> reader(fixture.dataSource()).read(plan(wrongProfile),
                        QueryExecutionDeadline.start(Duration.ofSeconds(8)), new QueryCancellationContext()),
                "DORIS_ODS_PAYMENT_STORAGE_PROFILE_MISMATCH");
        verify(fixture.dataSource(), never()).getConnection();
    }

    @Test
    void declaresItsOwnStorageProfileOnly() {
        DorisOdsPaymentPhysicalReader reader =
                new DorisOdsPaymentPhysicalReader(mock(DataSource.class), Duration.ofMillis(250));

        assertThat(reader.storageEngine()).isEqualTo("DORIS");
        assertThat(reader.storageProfileId()).isEqualTo("doris-ods-payment-poc-v1");
        assertThat(reader.storageProfileId()).isNotEqualTo(OdsPaymentPocRow.TABLE);
    }

    private static void assertViolation(org.assertj.core.api.ThrowableAssert.ThrowingCallable action,
                                       String expectedCode) {
        assertThatThrownBy(action)
                .isInstanceOf(QueryExecutionService.ReaderContractViolationException.class)
                .hasMessageContaining(expectedCode);
    }

    private static DorisOdsPaymentPhysicalReader reader(DataSource dataSource) {
        return new DorisOdsPaymentPhysicalReader(dataSource, Duration.ofMillis(250));
    }

    private static QueryPlanner.PhysicalMember member(OdsPaymentPocRow row, String locator) {
        return new QueryPlanner.PhysicalMember(
                OdsPaymentPocRow.TABLE, "OBJECT", locator,
                "sha256:" + row.contentDigest(), OdsPaymentPocRow.schemaDigest(), row.contentDigest(),
                1L, (long) row.canonicalBytes().length,
                "DORIS", OdsPaymentPocRow.STORAGE_PROFILE_ID);
    }

    private static QueryPlanner.LogicalQueryPlan plan(QueryPlanner.PhysicalMember member) {
        return new QueryPlanner.LogicalQueryPlan(
                "ods-payments.search", "v1", "dataset.poc.ods-payments", "version-1", "publication-1",
                1, "manifest-1", "a".repeat(64), "2",
                com.mtx.dataplatform.contracts.poc.OdsPaymentPocReadModel.datasetReadContract().identity(),
                com.mtx.dataplatform.contracts.QueryDefinitionDigestCalculator.PROFILE, "c".repeat(64),
                new com.mtx.dataplatform.contracts.QueryDefinition.PagePolicy(10, 100),
                new com.mtx.dataplatform.contracts.QueryDefinition.ExecutionLimits(100, 10_000, 1, 0),
                OdsPaymentPocRow.LOGICAL_OBJECT_ID, OdsPaymentPocRow.TABLE,
                List.of(member),
                List.of(
                        new QueryPlanner.FieldBinding("field.order-id", "order_id"),
                        new QueryPlanner.FieldBinding("field.pay-type", "pay_type"),
                        new QueryPlanner.FieldBinding("field.amount", "amount"),
                        new QueryPlanner.FieldBinding("field.currency", "currency")),
                List.of(), List.of(), Map.of(), 1, 10);
    }

    private static Fixture fixture(OdsPaymentPocRow row, boolean found, boolean ambiguous, boolean schemaMatches)
            throws SQLException {
        DataSource dataSource = mock(DataSource.class);
        Connection connection = mock(Connection.class);
        PreparedStatement describe = mock(PreparedStatement.class);
        PreparedStatement select = mock(PreparedStatement.class);
        ResultSet schemaRows = mock(ResultSet.class);
        ResultSet rowRows = mock(ResultSet.class);

        when(dataSource.getConnection()).thenReturn(connection);
        when(connection.prepareStatement(DorisOdsPaymentPhysicalReader.DESCRIBE_SQL)).thenReturn(describe);
        when(connection.prepareStatement(DorisOdsPaymentPhysicalReader.SELECT_SQL)).thenReturn(select);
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
        when(rowRows.getString(eq("order_id"))).thenReturn(row.orderId());
        when(rowRows.getString(eq("pay_type"))).thenReturn(row.payType());
        when(rowRows.getString(eq("amount"))).thenReturn(row.amount());
        when(rowRows.getString(eq("currency"))).thenReturn(row.currency());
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
                new String[]{"order_id", "varchar(128)", "No", "false"},
                new String[]{"pay_type", "varchar(32)", "No", "false"},
                new String[]{"amount", "decimal(18,2)", "No", "false"},
                new String[]{"currency", "char(3)", "No", "false"},
                new String[]{"input_ref", "varchar(512)", "No", "false"},
                new String[]{"input_version", "varchar(256)", "No", "false"},
                new String[]{"input_content_type", "varchar(128)", "No", "false"},
                new String[]{"raw_payload_sha256", "char(64)", "No", "false"});
    }

    private static List<String[]> mismatchedSchema() {
        List<String[]> schema = new java.util.ArrayList<>(expectedSchema());
        // 模拟物理表把 amount 建成了 VARCHAR：Reader 必须拒绝而不是尝试隐式转换。
        schema.set(6, new String[]{"amount", "varchar(32)", "No", "false"});
        return schema;
    }

    private record Fixture(DataSource dataSource, Connection connection, PreparedStatement statement) { }
}
