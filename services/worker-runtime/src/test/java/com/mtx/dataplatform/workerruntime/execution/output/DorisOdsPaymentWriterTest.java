package com.mtx.dataplatform.workerruntime.execution.output;

import com.mtx.dataplatform.contracts.poc.OdsPaymentPocRow;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 验证支付观察物理写入端口的 SQL 形状与读回歧义处理。
 *
 * <p>Mock JDBC，不连接 Doris：只证明列顺序、参数绑定与 Claim 身份使用正确。</p>
 */
class DorisOdsPaymentWriterTest {

    @SuppressWarnings("unchecked")
    private static RowMapper<OdsPaymentPocRow> anyRowMapper() {
        return any(RowMapper.class);
    }

    private static OdsPaymentPocRow row() {
        return new OdsPaymentPocRow(
                "task-1", "attempt-1", 7, 3,
                "ORDER-1", "ONLINE", "12.50", "CNY",
                "ingestion-record/1/raw-payload", "v1", "application/json", "a".repeat(64));
    }

    @Test
    void insertsAllClaimAndPaymentFieldsIntoTheFixedPaymentTable() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.update(eq(DorisOdsPaymentWriter.INSERT_SQL),
                eq("task-1"), eq("attempt-1"), eq(7L), eq(3L),
                eq("ORDER-1"), eq("ONLINE"), eq("12.50"), eq("CNY"),
                eq("ingestion-record/1/raw-payload"), eq("v1"), eq("application/json"),
                eq("a".repeat(64)))).thenReturn(1);

        new DorisOdsPaymentWriter(jdbc).write(row());

        verify(jdbc).update(eq(DorisOdsPaymentWriter.INSERT_SQL),
                eq("task-1"), eq("attempt-1"), eq(7L), eq(3L),
                eq("ORDER-1"), eq("ONLINE"), eq("12.50"), eq("CNY"),
                eq("ingestion-record/1/raw-payload"), eq("v1"), eq("application/json"),
                eq("a".repeat(64)));
    }

    @Test
    void readsBackUsingAllFourClaimIdentityFields() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.query(eq(DorisOdsPaymentWriter.SELECT_SQL), anyRowMapper(),
                eq("task-1"), eq("attempt-1"), eq(7L), eq(3L))).thenReturn(List.of(row()));

        DorisOdsPaymentWriter.ReadResult result =
                new DorisOdsPaymentWriter(jdbc).read("task-1", "attempt-1", 7, 3);

        assertThat(result.present()).isTrue();
        assertThat(result.row()).isEqualTo(row());
        verify(jdbc).query(eq(DorisOdsPaymentWriter.SELECT_SQL), anyRowMapper(),
                eq("task-1"), eq("attempt-1"), eq(7L), eq(3L));
    }

    @Test
    void reportsNotFoundWhenNoPhysicalRowExists() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.query(eq(DorisOdsPaymentWriter.SELECT_SQL), anyRowMapper(),
                eq("task-1"), eq("attempt-1"), eq(7L), eq(3L))).thenReturn(List.of());

        assertThat(new DorisOdsPaymentWriter(jdbc).read("task-1", "attempt-1", 7, 3).present())
                .isFalse();
    }

    @Test
    void rejectsAmbiguousReadBackInsteadOfSelectingAnArbitraryRow() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.query(eq(DorisOdsPaymentWriter.SELECT_SQL), anyRowMapper(),
                eq("task-1"), eq("attempt-1"), eq(7L), eq(3L)))
                .thenReturn(List.of(row(), row()));

        assertThatThrownBy(() -> new DorisOdsPaymentWriter(jdbc).read("task-1", "attempt-1", 7, 3))
                .isInstanceOf(DorisOdsPaymentWriter.AmbiguousOdsPaymentException.class)
                .hasMessage("DORIS_ODS_PAYMENT_RESULT_AMBIGUOUS");
    }

    @Test
    void targetsOnlyTheIsolatedPaymentTable() {
        assertThat(DorisOdsPaymentWriter.INSERT_SQL).contains("data_platform_poc.ods_payment_poc");
        assertThat(DorisOdsPaymentWriter.SELECT_SQL).contains("data_platform_poc.ods_payment_poc");
        assertThat(DorisOdsPaymentWriter.INSERT_SQL).doesNotContain("ods_order_poc");
        assertThat(DorisOdsPaymentWriter.SELECT_SQL).doesNotContain("ods_order_poc");
    }
}
