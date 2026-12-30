package com.mtx.dataplatform.workerruntime.execution.output;

import com.mtx.dataplatform.contracts.example.DwdTaobaoShangouOrderItemBatch;
import com.mtx.dataplatform.contracts.example.DwdTaobaoShangouOrderItemRow;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 按 Claim 已有物理行决定商品明细批次如何写入。
 *
 * <p>只比较 {@code item_line_key} 与整行内容：已有行必须是期望批次的子集且内容全等，
 * 才允许补写缺失行。多出来的键、重复键或内容漂移一律冲突，禁止覆盖。</p>
 */
final class DwdTaobaoShangouOrderItemClaimWritePlan {

    enum Action {
        ALREADY_COMPLETE,
        INSERT_ROWS,
        CONFLICT
    }

    record Plan(Action action, List<DwdTaobaoShangouOrderItemRow> rowsToInsert, String conflictCode) {
        Plan {
            rowsToInsert = List.copyOf(rowsToInsert);
        }
    }

    private DwdTaobaoShangouOrderItemClaimWritePlan() {
    }

    static Plan of(List<DwdTaobaoShangouOrderItemRow> existingRows, DwdTaobaoShangouOrderItemBatch expected) {
        Objects.requireNonNull(existingRows, "existingRows");
        Objects.requireNonNull(expected, "expected");
        if (existingRows.isEmpty()) {
            return new Plan(Action.INSERT_ROWS, expected.rows(), null);
        }

        Map<String, DwdTaobaoShangouOrderItemRow> expectedByKey = new HashMap<>();
        for (DwdTaobaoShangouOrderItemRow row : expected.rows()) {
            expectedByKey.put(row.itemLineKey(), row);
        }

        Set<String> seenKeys = new HashSet<>();
        for (DwdTaobaoShangouOrderItemRow existing : existingRows) {
            if (!seenKeys.add(existing.itemLineKey())) {
                return conflict("DWD_TAOBAO_SHANGOU_ORDER_ITEM_EXISTING_LINE_KEY_DUPLICATE");
            }
            DwdTaobaoShangouOrderItemRow expectedRow = expectedByKey.get(existing.itemLineKey());
            if (expectedRow == null) {
                return conflict("DWD_TAOBAO_SHANGOU_ORDER_ITEM_EXISTING_LINE_KEY_UNEXPECTED");
            }
            if (!expectedRow.equals(existing)) {
                return conflict("DWD_TAOBAO_SHANGOU_ORDER_ITEM_CLAIM_CONTENT_CONFLICT");
            }
        }

        List<DwdTaobaoShangouOrderItemRow> missing = new ArrayList<>();
        for (DwdTaobaoShangouOrderItemRow expectedRow : expected.rows()) {
            if (!seenKeys.contains(expectedRow.itemLineKey())) {
                missing.add(expectedRow);
            }
        }
        if (missing.isEmpty()) {
            return new Plan(Action.ALREADY_COMPLETE, List.of(), null);
        }
        return new Plan(Action.INSERT_ROWS, missing, null);
    }

    private static Plan conflict(String code) {
        return new Plan(Action.CONFLICT, List.of(), code);
    }
}
