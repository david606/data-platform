package com.mtx.dataplatform.contracts.example;

import com.mtx.dataplatform.contracts.CanonicalRow;
import com.mtx.dataplatform.contracts.ClaimRowCanonicalizer;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * 同一 Claim 下的商品明细批次。
 *
 * <p>平台 Writer 适配器仍按「一个 Claim 一个 CanonicalRow」做幂等与冲突判定。
 * 本对象把 N 条物理行编码为单一规范化字节序列：先写行数，再按 {@code item_seq}
 * 顺序拼接各行 {@link DwdTaobaoShangouOrderItemRow#canonicalBytes()}。
 * Manifest {@code rowCount} 必须等于 {@link #rowCount()}。</p>
 */
public record DwdTaobaoShangouOrderItemBatch(List<DwdTaobaoShangouOrderItemRow> rows) implements CanonicalRow {

    public DwdTaobaoShangouOrderItemBatch {
        Objects.requireNonNull(rows, "rows");
        if (rows.isEmpty()) {
            throw new IllegalArgumentException("DWD_TAOBAO_SHANGOU_ORDER_ITEM_BATCH_EMPTY");
        }
        List<DwdTaobaoShangouOrderItemRow> copy = new ArrayList<>(rows.size());
        Set<String> keys = new HashSet<>();
        DwdTaobaoShangouOrderItemRow first = rows.getFirst();
        Objects.requireNonNull(first, "row");
        int expectedSeq = 0;
        for (DwdTaobaoShangouOrderItemRow row : rows) {
            Objects.requireNonNull(row, "row");
            if (!first.taskId().equals(row.taskId())
                    || !first.attemptId().equals(row.attemptId())
                    || first.fencingToken() != row.fencingToken()
                    || first.claimGeneration() != row.claimGeneration()) {
                throw new IllegalArgumentException("DWD_TAOBAO_SHANGOU_ORDER_ITEM_BATCH_CLAIM_MISMATCH");
            }
            if (!first.orderId().equals(row.orderId())) {
                throw new IllegalArgumentException("DWD_TAOBAO_SHANGOU_ORDER_ITEM_BATCH_ORDER_MISMATCH");
            }
            if (row.itemSeq() != expectedSeq) {
                throw new IllegalArgumentException("DWD_TAOBAO_SHANGOU_ORDER_ITEM_BATCH_SEQ_INVALID");
            }
            if (!keys.add(row.itemLineKey())) {
                throw new IllegalArgumentException("DWD_TAOBAO_SHANGOU_ORDER_ITEM_LINE_KEY_CONFLICT");
            }
            copy.add(row);
            expectedSeq++;
        }
        rows = List.copyOf(copy);
    }

    public long rowCount() {
        return rows.size();
    }

    public String orderId() {
        return rows.getFirst().orderId();
    }

    @Override
    public byte[] canonicalBytes() {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        output.writeBytes(ByteBuffer.allocate(Integer.BYTES).putInt(rows.size()).array());
        for (DwdTaobaoShangouOrderItemRow row : rows) {
            byte[] rowBytes = row.canonicalBytes();
            output.writeBytes(ByteBuffer.allocate(Integer.BYTES).putInt(rowBytes.length).array());
            output.writeBytes(rowBytes);
        }
        return output.toByteArray();
    }

    @Override
    public String contentDigest() {
        return ClaimRowCanonicalizer.sha256Hex(canonicalBytes());
    }
}
