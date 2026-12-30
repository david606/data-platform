package com.mtx.dataplatform.workerruntime.execution.output;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.example.DwdTaobaoShangouOrderItemBatch;
import com.mtx.dataplatform.contracts.example.DwdTaobaoShangouOrderItemRow;
import com.mtx.dataplatform.workerruntime.execution.taobao.TaobaoShangouOrderItemTransformer;
import com.mtx.dataplatform.workerruntime.execution.taobao.TaobaoShangouOrderItemTransformerTest;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class DwdTaobaoShangouOrderItemClaimWritePlanTest {

    @Test
    void insertsAllRowsWhenClaimIsEmpty() throws Exception {
        DwdTaobaoShangouOrderItemBatch expected = sampleBatch();
        DwdTaobaoShangouOrderItemClaimWritePlan.Plan plan =
                DwdTaobaoShangouOrderItemClaimWritePlan.of(List.of(), expected);
        assertThat(plan.action()).isEqualTo(DwdTaobaoShangouOrderItemClaimWritePlan.Action.INSERT_ROWS);
        assertThat(plan.rowsToInsert()).containsExactlyElementsOf(expected.rows());
    }

    @Test
    void insertsOnlyMissingRowsWhenPartialBatchMatches() throws Exception {
        DwdTaobaoShangouOrderItemBatch expected = sampleBatch();
        List<DwdTaobaoShangouOrderItemRow> existing = expected.rows().subList(0, 2);
        DwdTaobaoShangouOrderItemClaimWritePlan.Plan plan =
                DwdTaobaoShangouOrderItemClaimWritePlan.of(existing, expected);
        assertThat(plan.action()).isEqualTo(DwdTaobaoShangouOrderItemClaimWritePlan.Action.INSERT_ROWS);
        assertThat(plan.rowsToInsert()).containsExactlyElementsOf(expected.rows().subList(2, 6));
    }

    @Test
    void completesWhenExistingRowsAlreadyMatchFullBatch() throws Exception {
        DwdTaobaoShangouOrderItemBatch expected = sampleBatch();
        DwdTaobaoShangouOrderItemClaimWritePlan.Plan plan =
                DwdTaobaoShangouOrderItemClaimWritePlan.of(expected.rows(), expected);
        assertThat(plan.action()).isEqualTo(DwdTaobaoShangouOrderItemClaimWritePlan.Action.ALREADY_COMPLETE);
        assertThat(plan.rowsToInsert()).isEmpty();
    }

    @Test
    void conflictsWhenExistingRowContentDiffers() throws Exception {
        DwdTaobaoShangouOrderItemBatch expected = sampleBatch();
        List<DwdTaobaoShangouOrderItemRow> existing = new ArrayList<>(expected.rows().subList(0, 2));
        existing.set(0, withLineAmount(existing.getFirst(), "13.500000"));
        DwdTaobaoShangouOrderItemClaimWritePlan.Plan plan =
                DwdTaobaoShangouOrderItemClaimWritePlan.of(existing, expected);
        assertThat(plan.action()).isEqualTo(DwdTaobaoShangouOrderItemClaimWritePlan.Action.CONFLICT);
        assertThat(plan.conflictCode()).isEqualTo("DWD_TAOBAO_SHANGOU_ORDER_ITEM_CLAIM_CONTENT_CONFLICT");
        assertThat(plan.rowsToInsert()).isEmpty();
    }

    @Test
    void conflictsWhenExistingContainsUnexpectedLineKey() throws Exception {
        DwdTaobaoShangouOrderItemBatch expected = sampleBatch();
        DwdTaobaoShangouOrderItemRow unexpected = withLineKey(expected.rows().getFirst(), "unexpected-line");
        DwdTaobaoShangouOrderItemClaimWritePlan.Plan plan =
                DwdTaobaoShangouOrderItemClaimWritePlan.of(List.of(unexpected), expected);
        assertThat(plan.action()).isEqualTo(DwdTaobaoShangouOrderItemClaimWritePlan.Action.CONFLICT);
        assertThat(plan.conflictCode()).isEqualTo("DWD_TAOBAO_SHANGOU_ORDER_ITEM_EXISTING_LINE_KEY_UNEXPECTED");
    }

    static DwdTaobaoShangouOrderItemBatch sampleBatch() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        List<DwdTaobaoShangouOrderItemRow> rows = TaobaoShangouOrderItemTransformer.expand(
                "8097180360010136914",
                mapper.readTree(TaobaoShangouOrderItemTransformerTest.packageFixture()),
                TaobaoShangouOrderItemTransformerTest.header(),
                "vheader", "vdetail", "ods-detail-task", "ods-detail-attempt", 1L, 1L, "a".repeat(64),
                "task-taobao-item-1", "attempt-taobao-item-1", 11L, 2L);
        return new DwdTaobaoShangouOrderItemBatch(rows);
    }

    static DwdTaobaoShangouOrderItemRow withLineAmount(DwdTaobaoShangouOrderItemRow row, String lineAmount) {
        return new DwdTaobaoShangouOrderItemRow(
                row.taskId(), row.attemptId(), row.fencingToken(), row.claimGeneration(),
                row.itemLineKey(), row.orderId(), row.itemSeq(), row.parentItemLineKey(),
                row.itemType(), row.itemTypeRule(), row.itemTypeEvidence(),
                row.platformItemIdRaw(), row.platformSkuIdRaw(), row.uniqueIdRaw(),
                row.rawFoodType(), row.rawGroupType(),
                row.quantity(), row.unitPrice(), lineAmount, row.userPayAmount(),
                row.ownsOrderAmount(), row.amountUnit(), row.amountSemantics(),
                row.amountEvidence(), row.joinRule(),
                row.sourceHeaderDatasetVersionId(), row.sourceHeaderTaskId(), row.sourceHeaderAttemptId(),
                row.sourceHeaderFencingToken(), row.sourceHeaderClaimGeneration(),
                row.sourceHeaderContentDigest(),
                row.sourceDetailDatasetVersionId(), row.sourceDetailTaskId(), row.sourceDetailAttemptId(),
                row.sourceDetailFencingToken(), row.sourceDetailClaimGeneration(),
                row.sourceDetailContentDigest());
    }

    private static DwdTaobaoShangouOrderItemRow withLineKey(DwdTaobaoShangouOrderItemRow row, String itemLineKey) {
        return new DwdTaobaoShangouOrderItemRow(
                row.taskId(), row.attemptId(), row.fencingToken(), row.claimGeneration(),
                itemLineKey, row.orderId(), row.itemSeq(), row.parentItemLineKey(),
                row.itemType(), row.itemTypeRule(), row.itemTypeEvidence(),
                row.platformItemIdRaw(), row.platformSkuIdRaw(), row.uniqueIdRaw(),
                row.rawFoodType(), row.rawGroupType(),
                row.quantity(), row.unitPrice(), row.lineAmount(), row.userPayAmount(),
                row.ownsOrderAmount(), row.amountUnit(), row.amountSemantics(),
                row.amountEvidence(), row.joinRule(),
                row.sourceHeaderDatasetVersionId(), row.sourceHeaderTaskId(), row.sourceHeaderAttemptId(),
                row.sourceHeaderFencingToken(), row.sourceHeaderClaimGeneration(),
                row.sourceHeaderContentDigest(),
                row.sourceDetailDatasetVersionId(), row.sourceDetailTaskId(), row.sourceDetailAttemptId(),
                row.sourceDetailFencingToken(), row.sourceDetailClaimGeneration(),
                row.sourceDetailContentDigest());
    }
}
