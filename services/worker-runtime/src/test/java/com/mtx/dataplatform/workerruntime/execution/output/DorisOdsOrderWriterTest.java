package com.mtx.dataplatform.workerruntime.execution.output;

import com.mtx.dataplatform.contracts.poc.OdsOrderPocRow;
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

class DorisOdsOrderWriterTest {

    @SuppressWarnings("unchecked")
    private static RowMapper<OdsOrderPocRow> anyRowMapper() {
        return any(RowMapper.class);
    }

    private static OdsOrderPocRow row() {
        return new OdsOrderPocRow(
                "task-1", "attempt-1", 7, 3, "ORDER-1",
                "ingestion/record-1", "v1", "application/json", "a".repeat(64));
    }

    @Test
    void insertsAllClaimAndOrderFieldsIntoTheFixedOdsTable() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.update(eq(DorisOdsOrderWriter.INSERT_SQL),
                eq("task-1"), eq("attempt-1"), eq(7L), eq(3L),
                eq("ORDER-1"), eq("ingestion/record-1"), eq("v1"),
                eq("application/json"), eq("a".repeat(64)))).thenReturn(1);

        new DorisOdsOrderWriter(jdbc).write(row());

        verify(jdbc).update(eq(DorisOdsOrderWriter.INSERT_SQL),
                eq("task-1"), eq("attempt-1"), eq(7L), eq(3L),
                eq("ORDER-1"), eq("ingestion/record-1"), eq("v1"),
                eq("application/json"), eq("a".repeat(64)));
    }

    @Test
    void readsBackUsingAllFourClaimIdentityFields() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.query(eq(DorisOdsOrderWriter.SELECT_SQL), anyRowMapper(),
                eq("task-1"), eq("attempt-1"), eq(7L), eq(3L))).thenReturn(List.of(row()));

        DorisOdsOrderWriter.ReadResult result =
                new DorisOdsOrderWriter(jdbc).read("task-1", "attempt-1", 7, 3);

        assertThat(result.present()).isTrue();
        assertThat(result.row()).isEqualTo(row());
        verify(jdbc).query(eq(DorisOdsOrderWriter.SELECT_SQL), anyRowMapper(),
                eq("task-1"), eq("attempt-1"), eq(7L), eq(3L));
    }

    @Test
    void rejectsAmbiguousReadBackInsteadOfSelectingAnArbitraryRow() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.query(eq(DorisOdsOrderWriter.SELECT_SQL), anyRowMapper(),
                eq("task-1"), eq("attempt-1"), eq(7L), eq(3L)))
                .thenReturn(List.of(row(), row()));

        assertThatThrownBy(() -> new DorisOdsOrderWriter(jdbc).read("task-1", "attempt-1", 7, 3))
                .isInstanceOf(DorisOdsOrderWriter.AmbiguousOdsOrderException.class)
                .hasMessage("DORIS_ODS_ORDER_RESULT_AMBIGUOUS");
    }
}
