package com.mtx.dataplatform.workerruntime.execution.output;

import com.mtx.dataplatform.contracts.example.DwdTaobaoShangouOrderItemBatch;
import com.mtx.dataplatform.contracts.example.DwdTaobaoShangouOrderItemRow;
import com.mtx.dataplatform.workerruntime.execution.LocalWorkerOutputWriter;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class DorisDwdTaobaoShangouOrderItemWriterTest {

    @Test
    void writesWholeClaimBatchWithSingleMultiRowInsert() throws Exception {
        DwdTaobaoShangouOrderItemBatch batch = DwdTaobaoShangouOrderItemClaimWritePlanTest.sampleBatch();
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        stubRead(jdbc, batch, List.of());
        when(jdbc.update(anyString(), any(Object[].class))).thenReturn(6);

        new DorisDwdTaobaoShangouOrderItemWriter(jdbc).write(batch);

        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<Object[]> args = ArgumentCaptor.forClass(Object[].class);
        verify(jdbc).update(sql.capture(), args.capture());
        assertThat(sql.getValue()).isEqualTo(DorisDwdTaobaoShangouOrderItemWriter.insertSql(6));
        assertThat(sql.getValue().split("\\), \\(", -1)).hasSize(6);
        assertThat(args.getValue()).hasSize(6 * DorisDwdTaobaoShangouOrderItemWriter.COLUMN_COUNT);
        assertThat(args.getValue()[4]).isEqualTo(batch.rows().getFirst().itemLineKey());
    }

    @Test
    void recoversPartialClaimByInsertingOnlyMissingRows() throws Exception {
        DwdTaobaoShangouOrderItemBatch batch = DwdTaobaoShangouOrderItemClaimWritePlanTest.sampleBatch();
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        stubRead(jdbc, batch, batch.rows().subList(0, 2));
        when(jdbc.update(anyString(), any(Object[].class))).thenReturn(4);

        new DorisDwdTaobaoShangouOrderItemWriter(jdbc).write(batch);

        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<Object[]> args = ArgumentCaptor.forClass(Object[].class);
        verify(jdbc).update(sql.capture(), args.capture());
        assertThat(sql.getValue()).isEqualTo(DorisDwdTaobaoShangouOrderItemWriter.insertSql(4));
        assertThat(args.getValue()[4]).isEqualTo(batch.rows().get(2).itemLineKey());
    }

    @Test
    void skipsInsertWhenClaimBatchAlreadyComplete() throws Exception {
        DwdTaobaoShangouOrderItemBatch batch = DwdTaobaoShangouOrderItemClaimWritePlanTest.sampleBatch();
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        stubRead(jdbc, batch, batch.rows());

        new DorisDwdTaobaoShangouOrderItemWriter(jdbc).write(batch);

        verify(jdbc, never()).update(anyString(), any(Object[].class));
    }

    @Test
    void rejectsPartialClaimWhenExistingContentConflicts() throws Exception {
        DwdTaobaoShangouOrderItemBatch batch = DwdTaobaoShangouOrderItemClaimWritePlanTest.sampleBatch();
        DwdTaobaoShangouOrderItemRow conflict =
                DwdTaobaoShangouOrderItemClaimWritePlanTest.withLineAmount(batch.rows().getFirst(), "13.500000");
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        stubRead(jdbc, batch, List.of(conflict));

        assertThatThrownBy(() -> new DorisDwdTaobaoShangouOrderItemWriter(jdbc).write(batch))
                .isInstanceOf(LocalWorkerOutputWriter.OutputConflictException.class)
                .hasMessage("DWD_TAOBAO_SHANGOU_ORDER_ITEM_CLAIM_CONTENT_CONFLICT");
        verify(jdbc, never()).update(anyString(), any(Object[].class));
    }

    @Test
    void treatsInvalidPartialBatchAsNotFoundSoRetryCanRecover() throws Exception {
        DwdTaobaoShangouOrderItemBatch batch = DwdTaobaoShangouOrderItemClaimWritePlanTest.sampleBatch();
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        stubRead(jdbc, batch, List.of(batch.rows().get(2)));

        DorisDwdTaobaoShangouOrderItemWriter.ReadResult result =
                new DorisDwdTaobaoShangouOrderItemWriter(jdbc)
                        .read("task-taobao-item-1", "attempt-taobao-item-1", 11L, 2L);

        assertThat(result.present()).isFalse();
    }

    @SuppressWarnings("unchecked")
    private static void stubRead(
            JdbcTemplate jdbc, DwdTaobaoShangouOrderItemBatch batch, List<DwdTaobaoShangouOrderItemRow> rows) {
        DwdTaobaoShangouOrderItemRow first = batch.rows().getFirst();
        when(jdbc.query(eq(DorisDwdTaobaoShangouOrderItemWriter.SELECT_SQL), any(RowMapper.class),
                eq(first.taskId()), eq(first.attemptId()), eq(first.fencingToken()), eq(first.claimGeneration())))
                .thenReturn(rows);
    }
}
