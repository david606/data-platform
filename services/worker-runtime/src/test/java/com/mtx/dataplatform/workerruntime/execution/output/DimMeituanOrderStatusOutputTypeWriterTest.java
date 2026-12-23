package com.mtx.dataplatform.workerruntime.execution.output;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.CanonicalRow;
import com.mtx.dataplatform.contracts.example.DimMeituanOrderStatusRow;
import com.mtx.dataplatform.workerruntime.execution.ClaimOutputTypeWriter;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

import java.sql.ResultSet;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 验证 DIM 订单状态维度输出类型的解析、写入与读回口径。
 *
 * <p>Mock JDBC，不连接 Doris。重点验证：</p>
 * <ol>
 *   <li>Claim 四元组由 {@link ClaimOutputTypeWriter.ClaimIdentity} 注入，不由 Executor 提供；</li>
 *   <li>{@code business_usable} 只接受 {@code "true"} / {@code "false"}；</li>
 *   <li>写入参数顺序与 DDL 列顺序一致。</li>
 * </ol>
 */
class DimMeituanOrderStatusOutputTypeWriterTest {

    private static final String DIGEST = "a".repeat(64);
    private static final ClaimOutputTypeWriter.ClaimIdentity IDENTITY =
            new ClaimOutputTypeWriter.ClaimIdentity("task-1", "attempt-1", 7L, 3L);

    private final ObjectMapper mapper = new ObjectMapper();

    private static String output(String businessUsable) {
        return """
                {"output_type":"DIM_MEITUAN_ORDER_STATUS_V1","rows":[{
                  "raw_status":"2",
                  "order_status":"UNVERIFIED",
                  "status_mapping_evidence":"CONFLICT",
                  "status_description":"官方文字未列出且冲突",
                  "business_usable":"%s",
                  "spec_reference":"DE-EXAMPLE-P1-specification.md §7.3",
                  "mapping_rule_version":"meituan-order-status/v1",
                  "source_task_id":"source-task-1",
                  "source_attempt_id":"source-attempt-1",
                  "source_raw_payload_sha256":"%s"
                }]}
                """.formatted(businessUsable, DIGEST);
    }

    private DimMeituanOrderStatusOutputTypeWriter writer(JdbcTemplate jdbc) {
        return new DimMeituanOrderStatusOutputTypeWriter(
                new DorisDimMeituanOrderStatusWriter(jdbc), mapper);
    }

    @Test
    void parsesBusinessRowAndInjectsClaimIdentity() {
        CanonicalRow row = writer(mock(JdbcTemplate.class)).parse(output("false"), IDENTITY);

        assertThat(row).isInstanceOf(DimMeituanOrderStatusRow.class);
        DimMeituanOrderStatusRow dim = (DimMeituanOrderStatusRow) row;
        assertThat(dim.taskId()).isEqualTo("task-1");
        assertThat(dim.attemptId()).isEqualTo("attempt-1");
        assertThat(dim.fencingToken()).isEqualTo(7L);
        assertThat(dim.claimGeneration()).isEqualTo(3L);
        assertThat(dim.rawStatus()).isEqualTo("2");
        assertThat(dim.businessUsable()).isFalse();
    }

    @Test
    void parsesTrueBusinessUsable() {
        DimMeituanOrderStatusRow dim = (DimMeituanOrderStatusRow)
                writer(mock(JdbcTemplate.class)).parse(output("true"), IDENTITY);
        assertThat(dim.businessUsable()).isTrue();
    }

    @Test
    void rejectsNonBooleanBusinessUsableInsteadOfCoercing() {
        assertThatThrownBy(() -> writer(mock(JdbcTemplate.class)).parse(output("1"), IDENTITY))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("BOOLEAN_INVALID");
    }

    @Test
    void rejectsOutputDeclaringAnotherOutputType() {
        String wrongType = output("false").replace("DIM_MEITUAN_ORDER_STATUS_V1", "SOMETHING_ELSE");

        assertThatThrownBy(() -> writer(mock(JdbcTemplate.class)).parse(wrongType, IDENTITY))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("OUTPUT_TYPE_MISMATCH");
    }

    @Test
    void rejectsMissingBusinessColumn() {
        String missing = output("false").replace("\"spec_reference\":", "\"unused_reference\":");

        assertThatThrownBy(() -> writer(mock(JdbcTemplate.class)).parse(missing, IDENTITY))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void insertsAllColumnsInDeclaredOrder() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.update(eq(DorisDimMeituanOrderStatusWriter.INSERT_SQL), any(Object[].class))).thenReturn(1);

        DimMeituanOrderStatusRow row = (DimMeituanOrderStatusRow)
                writer(jdbc).parse(output("false"), IDENTITY);
        writer(jdbc).insert(row);

        verify(jdbc).update(DorisDimMeituanOrderStatusWriter.INSERT_SQL,
                "task-1", "attempt-1", 7L, 3L,
                "2", "UNVERIFIED", "CONFLICT", "官方文字未列出且冲突",
                false, "DE-EXAMPLE-P1-specification.md §7.3", "meituan-order-status/v1",
                "source-task-1", "source-attempt-1", DIGEST);
    }

    @Test
    void readsBackByClaimIdentity() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        DimMeituanOrderStatusRow stored = (DimMeituanOrderStatusRow)
                writer(jdbc).parse(output("false"), IDENTITY);
        stubRead(jdbc, List.of(stored));

        ClaimOutputTypeWriter.ReadResult result = writer(jdbc).read(IDENTITY);

        assertThat(result.present()).isTrue();
        assertThat(result.row().contentDigest()).isEqualTo(stored.contentDigest());
    }

    @Test
    void reportsNotFoundWhenNoPhysicalRowExists() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        stubRead(jdbc, List.of());

        assertThat(writer(jdbc).read(IDENTITY).present()).isFalse();
    }

    @Test
    void rejectsAmbiguousPhysicalRows() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        DimMeituanOrderStatusRow stored = (DimMeituanOrderStatusRow)
                writer(jdbc).parse(output("false"), IDENTITY);
        stubRead(jdbc, List.of(stored, stored));

        assertThatThrownBy(() -> writer(jdbc).read(IDENTITY))
                .isInstanceOf(DorisDimMeituanOrderStatusWriter.AmbiguousDimMeituanOrderStatusException.class);
    }

    @Test
    void physicalLocatorCarriesOnlyTheClaimIdentityOnTheFixedTable() {
        assertThat(writer(mock(JdbcTemplate.class)).physicalLocator(IDENTITY))
                .isEqualTo("doris://data_platform_poc/dim_meituan_order_status/task-1/attempt-1/7/3");
    }

    @Test
    void schemaHasNoNullableColumns() {
        assertThat(writer(mock(JdbcTemplate.class)).nullableColumns()).isEmpty();
    }

    // ---------------------------------------------------------------- fixtures

    @SuppressWarnings("unchecked")
    private static RowMapper<DimMeituanOrderStatusRow> anyDimRowMapper() {
        return any(RowMapper.class);
    }

    private static void stubRead(JdbcTemplate jdbc, List<DimMeituanOrderStatusRow> rows) {
        when(jdbc.query(eq(DorisDimMeituanOrderStatusWriter.SELECT_SQL),
                anyDimRowMapper(), eq("task-1"), eq("attempt-1"), eq(7L), eq(3L)))
                .thenAnswer(invocation -> {
                    RowMapper<?> mapper = invocation.getArgument(1);
                    List<Object> mapped = new java.util.ArrayList<>();
                    for (int index = 0; index < rows.size(); index++) {
                        ResultSet resultSet = mock(ResultSet.class);
                        when(resultSet.getString("task_id")).thenReturn("task-1");
                        when(resultSet.getString("attempt_id")).thenReturn("attempt-1");
                        when(resultSet.getLong("fencing_token")).thenReturn(7L);
                        when(resultSet.getLong("claim_generation")).thenReturn(3L);
                        when(resultSet.getString("raw_status")).thenReturn("2");
                        when(resultSet.getString("order_status")).thenReturn("UNVERIFIED");
                        when(resultSet.getString("status_mapping_evidence")).thenReturn("CONFLICT");
                        when(resultSet.getString("status_description")).thenReturn("官方文字未列出且冲突");
                        when(resultSet.getBoolean("business_usable")).thenReturn(false);
                        when(resultSet.getString("spec_reference"))
                                .thenReturn("DE-EXAMPLE-P1-specification.md §7.3");
                        when(resultSet.getString("mapping_rule_version")).thenReturn("meituan-order-status/v1");
                        when(resultSet.getString("source_task_id")).thenReturn("source-task-1");
                        when(resultSet.getString("source_attempt_id")).thenReturn("source-attempt-1");
                        when(resultSet.getString("source_raw_payload_sha256")).thenReturn(DIGEST);
                        mapped.add(mapper.mapRow(resultSet, index));
                    }
                    return mapped;
                });
    }
}
