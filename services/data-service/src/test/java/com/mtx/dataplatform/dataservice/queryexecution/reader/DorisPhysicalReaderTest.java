package com.mtx.dataplatform.dataservice.queryexecution.reader;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.DatasetReadContractIdentity;
import com.mtx.dataplatform.contracts.QueryDefinition;
import com.mtx.dataplatform.contracts.QueryDefinitionDigestCalculator;
import com.mtx.dataplatform.dataservice.queryexecution.QueryCancellationContext;
import com.mtx.dataplatform.dataservice.queryexecution.QueryExecutionDeadline;
import com.mtx.dataplatform.dataservice.queryexecution.QueryExecutionService;
import com.mtx.dataplatform.dataservice.queryexecution.QueryPlanner;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class DorisPhysicalReaderTest {

    private static final String LOCATOR =
            "doris://data_platform_poc/poc_events/task-1/attempt-1/7/1";
    private static final String JSON =
            "{\"rows\":[{\"order_id\":\"ORDER-POC-001\"},{\"order_id\":\"ORDER-POC-002\"}]}";

    @Test
    void readsOneVerifiedJsonOutputAndUsesBoundIdentityParameters() throws Exception {
        JdbcFixture fixture = fixture(JSON, true, false);
        DorisPhysicalReader reader = reader(fixture.dataSource());

        PhysicalReadResult result = reader.read(plan(member(JSON, LOCATOR)),
                QueryExecutionDeadline.start(Duration.ofSeconds(5)), new QueryCancellationContext());

        assertThat(result.totalRows()).isEqualTo(2);
        assertThat(result.rows()).containsExactly(
                Map.of("field.order-id", "ORDER-POC-001"),
                Map.of("field.order-id", "ORDER-POC-002"));
        verify(fixture.connection()).prepareStatement(DorisPhysicalReader.SELECT_SQL);
        verify(fixture.statement()).setString(1, "task-1");
        verify(fixture.statement()).setString(2, "attempt-1");
        verify(fixture.statement()).setLong(3, 7L);
        verify(fixture.statement()).setLong(4, 1L);
        verify(fixture.statement()).setQueryTimeout(anyInt());
        verify(fixture.statement()).setMaxRows(2);
    }

    @Test
    void rejectsMissingPhysicalRow() throws Exception {
        JdbcFixture fixture = fixture(null, false, false);
        assertThatThrownBy(() -> reader(fixture.dataSource()).read(plan(member(JSON, LOCATOR)),
                QueryExecutionDeadline.start(Duration.ofSeconds(5)), new QueryCancellationContext()))
                .isInstanceOf(QueryExecutionService.ReaderContractViolationException.class)
                .hasMessage("DORIS_OBJECT_NOT_FOUND");
    }

    @Test
    void rejectsAmbiguousPhysicalRows() throws Exception {
        JdbcFixture fixture = fixture(JSON, true, true);
        assertThatThrownBy(() -> reader(fixture.dataSource()).read(plan(member(JSON, LOCATOR)),
                QueryExecutionDeadline.start(Duration.ofSeconds(5)), new QueryCancellationContext()))
                .isInstanceOf(QueryExecutionService.ReaderContractViolationException.class)
                .hasMessage("DORIS_RESULT_AMBIGUOUS");
    }

    @Test
    void rejectsTheOpaqueWorkerOutputUsedByTheEarlierPocInsteadOfInventingRows() throws Exception {
        String rawOutput = "mock-executor-output";
        JdbcFixture fixture = fixture(rawOutput, true, false);
        assertThatThrownBy(() -> reader(fixture.dataSource()).read(plan(member(rawOutput, LOCATOR)),
                QueryExecutionDeadline.start(Duration.ofSeconds(5)), new QueryCancellationContext()))
                .isInstanceOf(QueryExecutionService.ReaderContractViolationException.class)
                .hasMessage("DORIS_OUTPUT_JSON_INVALID");
    }

    @Test
    void rejectsDigestMismatchBeforeReturningRows() throws Exception {
        JdbcFixture fixture = fixture(JSON, true, false);
        QueryPlanner.PhysicalMember invalid = member(JSON, LOCATOR, "0".repeat(64));
        assertThatThrownBy(() -> reader(fixture.dataSource()).read(plan(invalid),
                QueryExecutionDeadline.start(Duration.ofSeconds(5)), new QueryCancellationContext()))
                .isInstanceOf(QueryExecutionService.ReaderContractViolationException.class)
                .hasMessage("DORIS_PHYSICAL_OBJECT_VERSION_MISMATCH");
    }

    @Test
    void rejectsInvalidLocatorBeforeOpeningAConnection() throws Exception {
        JdbcFixture fixture = fixture(JSON, true, false);
        assertThatThrownBy(() -> reader(fixture.dataSource()).read(
                plan(member(JSON, "doris://other-db/poc_events/task-1/attempt-1/7/1")),
                QueryExecutionDeadline.start(Duration.ofSeconds(5)), new QueryCancellationContext()))
                .isInstanceOf(QueryExecutionService.ReaderContractViolationException.class)
                .hasMessage("DORIS_PHYSICAL_LOCATOR_INVALID");
        verify(fixture.dataSource(), never()).getConnection();
    }

    @Test
    void doesNotAcquireAConnectionWhenTheRemainingBudgetCannotCoverPoolWaitAndStatementTimeout() throws Exception {
        JdbcFixture fixture = fixture(JSON, true, false);
        assertThatThrownBy(() -> reader(fixture.dataSource()).read(plan(member(JSON, LOCATOR)),
                QueryExecutionDeadline.start(Duration.ofSeconds(1)), new QueryCancellationContext()))
                .isInstanceOf(QueryExecutionService.QueryExecutionTimeoutException.class);
        verify(fixture.dataSource(), never()).getConnection();
    }

    private static DorisPhysicalReader reader(DataSource dataSource) {
        return new DorisPhysicalReader(dataSource, new ObjectMapper(), Duration.ofMillis(250));
    }

    private static QueryPlanner.LogicalQueryPlan plan(QueryPlanner.PhysicalMember member) {
        return new QueryPlanner.LogicalQueryPlan("orders.search", "v1", "dataset.poc.orders",
                "version-1", "publication-1", 1, "manifest-1", "a".repeat(64), "2",
                new DatasetReadContractIdentity("dataset.poc.orders", "poc.worker-output", "v1",
                        "worker-output-v1", "b".repeat(64)),
                QueryDefinitionDigestCalculator.PROFILE, "c".repeat(64),
                new QueryDefinition.PagePolicy(10, 100),
                new QueryDefinition.ExecutionLimits(100, 3000, 0, 0),
                "worker-output", "worker-output.json", List.of(member),
                List.of(new QueryPlanner.FieldBinding("field.order-id", "order_id")),
                List.of(), List.of(), Map.of(), 1, 10);
    }

    private static QueryPlanner.PhysicalMember member(String content, String locator) throws Exception {
        return member(content, locator, sha256(content));
    }

    private static QueryPlanner.PhysicalMember member(String content, String locator, String digest) throws Exception {
        String schemaDigest = sha256("worker-runtime-simulation-output/v1");
        return new QueryPlanner.PhysicalMember("output.json", "OBJECT", locator,
                "sha256:" + digest, schemaDigest, digest, null,
                (long) content.getBytes(StandardCharsets.UTF_8).length,
                "DORIS", "doris-poc-events-v1");
    }

    private static String sha256(String value) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(value.getBytes(StandardCharsets.UTF_8)));
    }

    private static JdbcFixture fixture(String content, boolean hasRow, boolean secondRow) throws Exception {
        DataSource dataSource = mock(DataSource.class);
        Connection connection = mock(Connection.class);
        PreparedStatement statement = mock(PreparedStatement.class);
        ResultSet resultSet = mock(ResultSet.class);
        when(dataSource.getConnection()).thenReturn(connection);
        when(connection.prepareStatement(eq(DorisPhysicalReader.SELECT_SQL))).thenReturn(statement);
        when(statement.executeQuery()).thenReturn(resultSet);
        if (hasRow) {
            when(resultSet.next()).thenReturn(true, secondRow, false);
            when(resultSet.getString("output_content")).thenReturn(content);
        } else {
            when(resultSet.next()).thenReturn(false);
        }
        return new JdbcFixture(dataSource, connection, statement);
    }

    private record JdbcFixture(DataSource dataSource, Connection connection, PreparedStatement statement) {
    }
}
