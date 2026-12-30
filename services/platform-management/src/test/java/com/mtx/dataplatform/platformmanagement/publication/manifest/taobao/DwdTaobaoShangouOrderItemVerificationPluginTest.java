package com.mtx.dataplatform.platformmanagement.publication.manifest.taobao;

import com.mtx.dataplatform.contracts.example.DwdTaobaoShangouOrderHeaderRow;
import com.mtx.dataplatform.contracts.example.DwdTaobaoShangouOrderItemBatch;
import com.mtx.dataplatform.contracts.example.DwdTaobaoShangouOrderItemRow;
import com.mtx.dataplatform.platformmanagement.publication.manifest.OutputManifest;
import com.mtx.dataplatform.platformmanagement.publication.manifest.PhysicalOutputVerifier;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 商品明细 Validation 必须按批次行数核验，不能要求 rowCount==1。
 */
class DwdTaobaoShangouOrderItemVerificationPluginTest {

    private static final String DIGEST = "a".repeat(64);

    @Test
    void verifiesBatchWhenManifestRowCountEqualsPhysicalRows() {
        DwdTaobaoShangouOrderItemBatch batch = sampleBatch();
        OutputManifest.Member member = member(batch, batch.rowCount());
        PhysicalOutputVerifier.VerificationResult result =
                DwdTaobaoShangouOrderItemVerificationPlugin.verifyBatchEvidence(member, batch);
        assertThat(result.status()).isEqualTo(PhysicalOutputVerifier.Status.VERIFIED);
        assertThat(result.observedRowCount()).isEqualTo(2L);
    }

    @Test
    void mismatchesWhenManifestRowCountIsOneForMultiRowBatch() {
        DwdTaobaoShangouOrderItemBatch batch = sampleBatch();
        OutputManifest.Member member = member(batch, 1L);
        PhysicalOutputVerifier.VerificationResult result =
                DwdTaobaoShangouOrderItemVerificationPlugin.verifyBatchEvidence(member, batch);
        assertThat(result.status()).isEqualTo(PhysicalOutputVerifier.Status.MISMATCH);
        assertThat(result.diagnosticCode()).isEqualTo("ROW_COUNT_MISMATCH");
    }

    private static OutputManifest.Member member(DwdTaobaoShangouOrderItemBatch batch, long rowCount) {
        return new OutputManifest.Member(
                DwdTaobaoShangouOrderItemRow.TABLE,
                DwdTaobaoShangouOrderItemRow.LOGICAL_OBJECT_ID,
                OutputManifest.ObjectKind.OBJECT,
                "doris://data_platform_poc/dwd_taobao_shangou_order_item/t/a/1/1",
                "sha256:" + batch.contentDigest(),
                DwdTaobaoShangouOrderItemRow.schemaDigest(),
                batch.contentDigest(),
                rowCount,
                (long) batch.canonicalBytes().length,
                "DORIS",
                DwdTaobaoShangouOrderItemRow.STORAGE_PROFILE_ID);
    }

    private static DwdTaobaoShangouOrderItemBatch sampleBatch() {
        DwdTaobaoShangouOrderHeaderRow header = new DwdTaobaoShangouOrderHeaderRow(
                "hdr-task", "hdr-attempt", 1, 1, "8097180360010136914", "S2", "10001", "valid",
                DwdTaobaoShangouOrderHeaderRow.STATUS_MAPPING_RULE,
                DwdTaobaoShangouOrderHeaderRow.STATUS_MAPPING_EVIDENCE,
                12800L,
                DwdTaobaoShangouOrderHeaderRow.AMOUNT_UNIT,
                DwdTaobaoShangouOrderHeaderRow.AMOUNT_SEMANTICS,
                DwdTaobaoShangouOrderHeaderRow.AMOUNT_EVIDENCE,
                DwdTaobaoShangouOrderHeaderRow.JOIN_RULE,
                "v217", "ods-217-task", "ods-217-attempt", "1", "1", DIGEST,
                "vdetail", "ods-detail-task", "ods-detail-attempt", "1", "1", DIGEST);
        List<DwdTaobaoShangouOrderItemRow> rows = new ArrayList<>();
        rows.add(row(header, 0, "parent-1", null, DwdTaobaoShangouOrderItemRow.ITEM_TYPE_PACKAGE_PARENT,
                "12.500000", "12.500000", true));
        rows.add(row(header, 1, "parent-1:PACKAGE_CHILD:g1:31:c1", "parent-1",
                DwdTaobaoShangouOrderItemRow.ITEM_TYPE_PACKAGE_CHILD, null, null, false));
        return new DwdTaobaoShangouOrderItemBatch(rows);
    }

    private static DwdTaobaoShangouOrderItemRow row(
            DwdTaobaoShangouOrderHeaderRow header,
            int seq,
            String key,
            String parent,
            String type,
            String lineAmount,
            String userPay,
            boolean owns
    ) {
        return new DwdTaobaoShangouOrderItemRow(
                "item-task", "item-attempt", 1, 1, key, header.orderId(), seq, parent,
                type, DwdTaobaoShangouOrderItemRow.ITEM_TYPE_RULE,
                DwdTaobaoShangouOrderItemRow.EVIDENCE_RAW_STORAGE_JSON,
                "11", "21", parent == null ? key : null, "7", "normal",
                "1.000000", "1.000000", lineAmount, userPay, owns,
                DwdTaobaoShangouOrderItemRow.AMOUNT_UNIT,
                DwdTaobaoShangouOrderItemRow.AMOUNT_SEMANTICS,
                DwdTaobaoShangouOrderItemRow.AMOUNT_EVIDENCE,
                DwdTaobaoShangouOrderItemRow.JOIN_RULE,
                "vheader", header.taskId(), header.attemptId(), "1", "1", header.contentDigest(),
                "vdetail", "ods-detail-task", "ods-detail-attempt", "1", "1", DIGEST);
    }
}
