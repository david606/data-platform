package com.mtx.dataplatform.dataservice.queryexecution.reader;

import com.mtx.dataplatform.contracts.DatasetReadContractIdentity;
import com.mtx.dataplatform.contracts.QueryDefinition;
import com.mtx.dataplatform.contracts.QueryDefinitionDigestCalculator;
import com.mtx.dataplatform.contracts.poc.OdsOrderPocReadModel;
import com.mtx.dataplatform.contracts.poc.OdsOrderPocRow;
import com.mtx.dataplatform.dataservice.queryexecution.QueryCancellationContext;
import com.mtx.dataplatform.dataservice.queryexecution.QueryExecutionDeadline;
import com.mtx.dataplatform.dataservice.queryexecution.QueryExecutionService;
import com.mtx.dataplatform.dataservice.queryexecution.QueryPlanner;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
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

class DorisOdsOrderPhysicalReaderTest {

    private static final String LOCATOR =
            "doris://data_platform_poc/ods_order_poc/task-1/attempt-1/7/1";
    private static final OdsOrderPocRow ROW = new OdsOrderPocRow(
            "task-1", "attempt-1", 7, 1, "ORDER-POC-001", "ingestion://raw/1",
            "sha256:input-version", "application/json", "a".repeat(64));

    @Test
    void readsOneSchemaAndManifestVerifiedOdsOrderAndUsesBoundClaimIdentity() throws Exception {
        Fixture fixture = fixture(ROW, true, false, true);
        PhysicalReadResult result = reader(fixture.dataSource()).read(
                plan(member(ROW, LOCATOR)), QueryExecutionDeadline.start(Duration.ofSeconds(8)),
                new QueryCancellationContext());

        assertThat(result.totalRows()).isEqualTo(1);
        assertThat(result.rows()).containsExactly(Map.of("field.order-id", "ORDER-POC-001"));
        verify(fixture.connection()).prepareStatement(DorisOdsOrderPhysicalReader.DESCRIBE_SQL);
        verify(fixture.connection()).prepareStatement(DorisOdsOrderPhysicalReader.SELECT_SQL);
        verify(fixture.statement()).setString(1, "task-1");
        verify(fixture.statement()).setString(2, "attempt-1");
        verify(fixture.statement()).setLong(3, 7L);
        verify(fixture.statement()).setLong(4, 1L);
        verify(fixture.statement()).setQueryTimeout(anyInt());
        verify(fixture.statement()).setMaxRows(2);
    }

    @Test
    void rejectsMissingOdsRow() throws Exception {
        Fixture fixture = fixture(ROW, false, false, true);
        assertViolation(() -> reader(fixture.dataSource()).read(plan(member(ROW, LOCATOR)),
                QueryExecutionDeadline.start(Duration.ofSeconds(8)), new QueryCancellationContext()),
                "DORIS_ODS_ORDER_NOT_FOUND");
    }

    @Test
    void rejectsAmbiguousOdsRows() throws Exception {
        Fixture fixture = fixture(ROW, true, true, true);
        assertViolation(() -> reader(fixture.dataSource()).read(plan(member(ROW, LOCATOR)),
                QueryExecutionDeadline.start(Duration.ofSeconds(8)), new QueryCancellationContext()),
                "DORIS_ODS_ORDER_RESULT_AMBIGUOUS");
    }

    @Test
    void rejectsLiveSchemaMismatch() throws Exception {
        Fixture fixture = fixture(ROW, true, false, false);
        assertViolation(() -> reader(fixture.dataSource()).read(plan(member(ROW, LOCATOR)),
                QueryExecutionDeadline.start(Duration.ofSeconds(8)), new QueryCancellationContext()),
                "DORIS_ODS_ORDER_SCHEMA_MISMATCH");
        verify(fixture.connection(), never()).prepareStatement(DorisOdsOrderPhysicalReader.SELECT_SQL);
    }

    @Test
    void rejectsManifestDigestMismatchBeforeReturningRow() throws Exception {
        Fixture fixture = fixture(ROW, true, false, true);
        QueryPlanner.PhysicalMember invalid = member(ROW, LOCATOR, "0".repeat(64));
        assertViolation(() -> reader(fixture.dataSource()).read(plan(invalid),
                QueryExecutionDeadline.start(Duration.ofSeconds(8)), new QueryCancellationContext()),
                "DORIS_ODS_ORDER_PHYSICAL_OBJECT_VERSION_MISMATCH");
    }

    @Test
    void rejectsInvalidLocatorBeforeOpeningConnection() throws Exception {
        Fixture fixture = fixture(ROW, true, false, true);
        assertViolation(() -> reader(fixture.dataSource()).read(
                plan(member(ROW, "doris://trade_warehouse/ods_order_poc/task-1/attempt-1/7/1")),
                QueryExecutionDeadline.start(Duration.ofSeconds(8)), new QueryCancellationContext()),
                "DORIS_ODS_ORDER_PHYSICAL_LOCATOR_INVALID");
        verify(fixture.dataSource(), never()).getConnection();
    }

    @Test
    void rejectsManifestSchemaDigestMismatchBeforeOpeningConnection() throws Exception {
        Fixture fixture = fixture(ROW, true, false, true);
        QueryPlanner.PhysicalMember original = member(ROW, LOCATOR);
        QueryPlanner.PhysicalMember invalid = new QueryPlanner.PhysicalMember(
                original.objectKey(), original.objectKind(), original.physicalLocator(),
                original.physicalObjectVersion(), "0".repeat(64), original.contentDigest(),
                original.rowCount(), original.byteSize(), original.storageEngine(), original.storageProfileId());
        assertViolation(() -> reader(fixture.dataSource()).read(plan(invalid),
                QueryExecutionDeadline.start(Duration.ofSeconds(8)), new QueryCancellationContext()),
                "DORIS_ODS_ORDER_SCHEMA_DIGEST_MISMATCH");
        verify(fixture.dataSource(), never()).getConnection();
    }

    private static DorisOdsOrderPhysicalReader reader(DataSource dataSource) {
        return new DorisOdsOrderPhysicalReader(dataSource, Duration.ofMillis(250));
    }

    private static void assertViolation(Runnable action, String code) {
        assertThatThrownBy(action::run)
                .isInstanceOf(QueryExecutionService.ReaderContractViolationException.class)
                .hasMessage(code);
    }

    private static QueryPlanner.LogicalQueryPlan plan(QueryPlanner.PhysicalMember member) {
        var contractIdentity = OdsOrderPocReadModel.datasetReadContract().identity();
        return new QueryPlanner.LogicalQueryPlan(
                OdsOrderPocReadModel.QUERY_ID, OdsOrderPocReadModel.QUERY_VERSION,
                OdsOrderPocReadModel.DATASET_ID,
                "version-1", "publication-1", 1, "manifest-1", "a".repeat(64), "2",
                contractIdentity,
                QueryDefinitionDigestCalculator.PROFILE, "c".repeat(64),
                new QueryDefinition.PagePolicy(10, 100),
                new QueryDefinition.ExecutionLimits(100, 3000, 0, 0),
                "ods-order-poc", "ods_order_poc", List.of(member),
                List.of(new QueryPlanner.FieldBinding("field.order-id", "order_id")),
                List.of(), List.of(), Map.of(), 1, 10);
    }

    private static QueryPlanner.PhysicalMember member(OdsOrderPocRow row, String locator) {
        return member(row, locator, row.contentDigest());
    }

    private static QueryPlanner.PhysicalMember member(OdsOrderPocRow row, String locator, String digest) {
        return new QueryPlanner.PhysicalMember("ods_order_poc", "OBJECT", locator,
                "sha256:" + digest, OdsOrderPocRow.schemaDigest(), digest, 1L,
                (long) row.canonicalBytes().length, "DORIS", OdsOrderPocRow.STORAGE_PROFILE_ID);
    }

    private static Fixture fixture(OdsOrderPocRow row, boolean hasRow, boolean secondRow, boolean validSchema)
            throws Exception {
        DataSource dataSource = mock(DataSource.class);
        Connection connection = mock(Connection.class);
        PreparedStatement describe = mock(PreparedStatement.class);
        PreparedStatement select = mock(PreparedStatement.class);
        ResultSet describeResult = mock(ResultSet.class);
        ResultSet selectResult = mock(ResultSet.class);
        when(dataSource.getConnection()).thenReturn(connection);
        when(connection.prepareStatement(eq(DorisOdsOrderPhysicalReader.DESCRIBE_SQL))).thenReturn(describe);
        when(connection.prepareStatement(eq(DorisOdsOrderPhysicalReader.SELECT_SQL))).thenReturn(select);
        when(describe.executeQuery()).thenReturn(describeResult);
        when(select.executeQuery()).thenReturn(selectResult);

        List<String[]> schema = List.of(
                new String[]{"task_id", "VARCHAR(128)", "false", "true"},
                new String[]{"attempt_id", "VARCHAR(128)", "false", "true"},
                new String[]{"fencing_token", "BIGINT", "false", "true"},
                new String[]{"claim_generation", "BIGINT", "false", "true"},
                new String[]{"order_id", validSchema ? "VARCHAR(128)" : "VARCHAR(64)", "false", "false"},
                new String[]{"input_ref", "VARCHAR(512)", "false", "false"},
                new String[]{"input_version", "VARCHAR(256)", "false", "false"},
                new String[]{"input_content_type", "VARCHAR(128)", "false", "false"},
                new String[]{"raw_payload_sha256", "CHAR(64)", "false", "false"});
        when(describeResult.next()).thenReturn(true, true, true, true, true, true, true, true, true, false);
        AtomicInteger index = new AtomicInteger();
        when(describeResult.getString("Field")).thenAnswer(invocation -> schema.get(index.get())[0]);
        when(describeResult.getString("Type")).thenAnswer(invocation -> schema.get(index.get())[1]);
        when(describeResult.getString("Null")).thenAnswer(invocation -> schema.get(index.get())[2]);
        when(describeResult.getString("Key")).thenAnswer(invocation -> {
            String key = schema.get(index.get())[3];
            index.incrementAndGet();
            return key;
        });

        if (hasRow) {
            when(selectResult.next()).thenReturn(true, secondRow, false);
            when(selectResult.getString("task_id")).thenReturn(row.taskId());
            when(selectResult.getString("attempt_id")).thenReturn(row.attemptId());
            when(selectResult.getLong("fencing_token")).thenReturn(row.fencingToken());
            when(selectResult.getLong("claim_generation")).thenReturn(row.claimGeneration());
            when(selectResult.getString("order_id")).thenReturn(row.orderId());
            when(selectResult.getString("input_ref")).thenReturn(row.inputRef());
            when(selectResult.getString("input_version")).thenReturn(row.inputVersion());
            when(selectResult.getString("input_content_type")).thenReturn(row.inputContentType());
            when(selectResult.getString("raw_payload_sha256")).thenReturn(row.rawPayloadSha256());
        } else {
            when(selectResult.next()).thenReturn(false);
        }
        return new Fixture(dataSource, connection, select);
    }

    private record Fixture(DataSource dataSource, Connection connection, PreparedStatement statement) { }
}
