package com.mtx.dataplatform.workerruntime.execution.taobao;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.example.DwdTaobaoShangouOrderHeaderRow;
import com.mtx.dataplatform.contracts.example.DwdTaobaoShangouOrderItemRow;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 商品明细展开规则。夹具均为 {@code SYNTHETIC_TEST}，不是真实淘宝报文。
 */
public class TaobaoShangouOrderItemTransformerTest {

    private static final String ORDER_ID = "8097180360010136914";
    private static final String DIGEST = "a".repeat(64);
    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Test
    void expandsRawStorageJsonPackageParentAndFiveChildren() throws Exception {
        List<DwdTaobaoShangouOrderItemRow> rows = expand(packageFixture());
        assertThat(rows).hasSize(6);
        DwdTaobaoShangouOrderItemRow parent = rows.getFirst();
        assertThat(parent.itemType()).isEqualTo(DwdTaobaoShangouOrderItemRow.ITEM_TYPE_PACKAGE_PARENT);
        assertThat(parent.itemTypeEvidence()).isEqualTo(DwdTaobaoShangouOrderItemRow.EVIDENCE_RAW_STORAGE_JSON);
        assertThat(parent.itemLineKey()).isEqualTo("syn-pkg-parent-1");
        assertThat(parent.ownsOrderAmount()).isTrue();
        assertThat(parent.lineAmount()).isEqualTo("12.500000");
        assertThat(parent.userPayAmount()).isEqualTo("12.500000");
        assertThat(parent.amountUnit()).isEqualTo("SOURCE_JSON_NUMBER");
        assertThat(parent.amountEvidence()).isEqualTo("UNVERIFIED");
        assertThat(parent.sourceHeaderContentDigest()).isEqualTo(header().contentDigest());
        assertThat(parent.sourceDetailContentDigest()).isEqualTo(DIGEST);
        for (int i = 1; i <= 5; i++) {
            DwdTaobaoShangouOrderItemRow child = rows.get(i);
            assertThat(child.itemType()).isEqualTo(DwdTaobaoShangouOrderItemRow.ITEM_TYPE_PACKAGE_CHILD);
            assertThat(child.parentItemLineKey()).isEqualTo(parent.itemLineKey());
            assertThat(child.itemLineKey()).isEqualTo(
                    "syn-pkg-parent-1:PACKAGE_CHILD:g-syn-1:3000" + i + ":sku-c" + i);
            assertThat(child.lineAmount()).isNull();
            assertThat(child.userPayAmount()).isNull();
            assertThat(child.ownsOrderAmount()).isFalse();
            assertThat(child.itemSeq()).isEqualTo(i);
        }
    }

    @Test
    void expandsSyntheticProductAndPackaging() throws Exception {
        String json = """
                {"id":"%s","groups":[
                  {"type":"normal","id":"g-p","items":[
                    {"id":11,"skuId":21,"quantity":2,"price":3.5,"total":7.0}]},
                  {"type":"EXTRA","id":"g-x","items":[
                    {"id":12,"skuId":22,"uniqueId":"syn-pack-1","quantity":1,"price":1.0,"total":1.0}]}
                ]}
                """.formatted(ORDER_ID);
        List<DwdTaobaoShangouOrderItemRow> rows = expand(json);
        assertThat(rows).hasSize(2);
        assertThat(rows.get(0).itemType()).isEqualTo(DwdTaobaoShangouOrderItemRow.ITEM_TYPE_PRODUCT);
        assertThat(rows.get(0).itemLineKey()).isEqualTo("11:21:0");
        assertThat(rows.get(0).itemTypeEvidence()).isEqualTo(DwdTaobaoShangouOrderItemRow.EVIDENCE_VERIFIED_CODE);
        assertThat(rows.get(1).itemType()).isEqualTo(DwdTaobaoShangouOrderItemRow.ITEM_TYPE_PACKAGING);
        assertThat(rows.get(1).itemLineKey()).isEqualTo("syn-pack-1");
        assertThat(rows.get(1).ownsOrderAmount()).isTrue();
    }

    @Test
    void usesFallbackKeyWhenUniqueIdMissing() throws Exception {
        String json = """
                {"id":"%s","groups":[{"type":"normal","id":"g1","items":[
                  {"id":11,"skuId":21,"quantity":1,"price":1,"total":1}]}]}
                """.formatted(ORDER_ID);
        assertThat(expand(json).getFirst().itemLineKey()).isEqualTo("11:21:0");
    }

    @Test
    void failsWhenLineKeyConflictsAcrossGroups() {
        String json = """
                {"id":"%s","groups":[
                  {"type":"normal","id":"g1","items":[
                    {"id":11,"skuId":21,"uniqueId":"same-key","quantity":1,"price":1,"total":1}]},
                  {"type":"normal","id":"g2","items":[
                    {"id":12,"skuId":22,"uniqueId":"same-key","quantity":1,"price":1,"total":1}]}
                ]}
                """.formatted(ORDER_ID);
        assertThatThrownBy(() -> expand(json))
                .isInstanceOf(TaobaoShangouOrderItemTransformer.TransformException.class)
                .hasMessage("TAOBAO_DWD_ITEMS_LINE_KEY_CONFLICT");
    }

    @Test
    void skipsMainRowMissingIdAndFailsWhenAllSkipped() throws Exception {
        String mixed = """
                {"id":"%s","groups":[{"type":"normal","id":"g1","items":[
                  {"skuId":21,"quantity":1,"price":1,"total":1,"foodGroup":[[{"id":99,"skuId":"c"}]]},
                  {"id":12,"skuId":22,"quantity":1,"price":2,"total":2}]}]}
                """.formatted(ORDER_ID);
        List<DwdTaobaoShangouOrderItemRow> rows = expand(mixed);
        assertThat(rows).hasSize(1);
        assertThat(rows.getFirst().platformItemIdRaw()).isEqualTo("12");

        String allMissing = """
                {"id":"%s","groups":[{"type":"normal","id":"g1","items":[
                  {"skuId":21,"quantity":1,"price":1,"total":1}]}]}
                """.formatted(ORDER_ID);
        assertThatThrownBy(() -> expand(allMissing))
                .hasMessage("TAOBAO_DWD_ITEMS_EMPTY");
    }

    @Test
    void failsWhenGroupsMissingEmptyOrNotArray() {
        assertThatThrownBy(() -> expand("{\"id\":\"" + ORDER_ID + "\"}"))
                .hasMessage("TAOBAO_DWD_ITEMS_GROUPS_INVALID");
        assertThatThrownBy(() -> expand("{\"id\":\"" + ORDER_ID + "\",\"groups\":[]}"))
                .hasMessage("TAOBAO_DWD_ITEMS_EMPTY");
        assertThatThrownBy(() -> expand("{\"id\":\"" + ORDER_ID + "\",\"groups\":{}}"))
                .hasMessage("TAOBAO_DWD_ITEMS_GROUPS_INVALID");
    }

    @Test
    void failsOnIllegalAmountTypeNegativeAndDecimalOverflow() {
        assertThatThrownBy(() -> expand(itemJson("\"1\"", "1", "1")))
                .hasMessage("TAOBAO_DWD_ITEMS_AMOUNT_TYPE_INVALID");
        assertThatThrownBy(() -> expand(itemJson("-1", "1", "1")))
                .hasMessage("TAOBAO_DWD_ITEMS_AMOUNT_NEGATIVE");
        assertThatThrownBy(() -> expand(itemJson("1", "1.1234567", "1")))
                .hasMessageContaining("AMOUNT_SCALE_EXCEEDED");
        assertThatThrownBy(() -> expand(itemJson("1", "1000000000000", "1")))
                .hasMessageContaining("AMOUNT_TOO_LARGE");
    }

    @Test
    void doesNotExpandSubFoodGroupItem() throws Exception {
        String json = """
                {"id":"%s","groups":[{"type":"normal","id":"g1","items":[{
                  "id":11,"skuId":21,"uniqueId":"p1","foodType":7,"quantity":1,"price":1,"total":1,
                  "foodGroup":[[{"id":31,"skuId":"c1","quantity":1,"price":1,"total":1,
                    "subFoodGroupItem":[{"id":41,"skuId":"s1"}]}]]
                }]}]}
                """.formatted(ORDER_ID);
        List<DwdTaobaoShangouOrderItemRow> rows = expand(json);
        assertThat(rows).hasSize(2);
        assertThat(rows.get(1).platformItemIdRaw()).isEqualTo("31");
    }

    private static String itemJson(String quantity, String price, String total) {
        return "{\"id\":\"" + ORDER_ID + "\",\"groups\":[{\"type\":\"normal\",\"id\":\"g1\",\"items\":[{"
                + "\"id\":11,\"skuId\":21,\"quantity\":" + quantity + ",\"price\":" + price
                + ",\"total\":" + total + "}]}]}";
    }

    private static List<DwdTaobaoShangouOrderItemRow> expand(String json) throws Exception {
        JsonNode body = MAPPER.readTree(json);
        DwdTaobaoShangouOrderHeaderRow header = header();
        return TaobaoShangouOrderItemTransformer.expand(
                ORDER_ID, body, header, "vheader",
                "vdetail", "ods-detail-task", "ods-detail-attempt", 1L, 1L, DIGEST,
                "dwd-task-1", "dwd-attempt-1", 1L, 1L);
    }

    public static String packageFixture() {
        return "{\"id\":\"" + ORDER_ID + "\",\"status\":\"valid\",\"onlinePaid\":true,\"totalPrice\":12800,"
                + "\"groups\":[{\"type\":\"normal\",\"id\":\"g-syn-1\",\"items\":[{"
                + "\"id\":10001,\"skuId\":20001,\"uniqueId\":\"syn-pkg-parent-1\",\"foodType\":7,"
                + "\"quantity\":1,\"price\":12.5,\"total\":12.5,\"userPrice\":12.5,"
                + "\"foodGroup\":["
                + "[{\"id\":30001,\"skuId\":\"sku-c1\",\"quantity\":1,\"price\":1.1,\"total\":1.1}],"
                + "[{\"id\":30002,\"skuId\":\"sku-c2\",\"quantity\":1,\"price\":1.2,\"total\":1.2}],"
                + "[{\"id\":30003,\"skuId\":\"sku-c3\",\"quantity\":1,\"price\":1.3,\"total\":1.3}],"
                + "[{\"id\":30004,\"skuId\":\"sku-c4\",\"quantity\":1,\"price\":1.4,\"total\":1.4}],"
                + "[{\"id\":30005,\"skuId\":\"sku-c5\",\"quantity\":1,\"price\":1.5,\"total\":1.5}]"
                + "]}]}]}";
    }

    public static DwdTaobaoShangouOrderHeaderRow header() {
        return new DwdTaobaoShangouOrderHeaderRow(
                "hdr-task", "hdr-attempt", 1, 1, ORDER_ID, "S2", "10001", "valid",
                DwdTaobaoShangouOrderHeaderRow.STATUS_MAPPING_RULE,
                DwdTaobaoShangouOrderHeaderRow.STATUS_MAPPING_EVIDENCE,
                12800L,
                DwdTaobaoShangouOrderHeaderRow.AMOUNT_UNIT,
                DwdTaobaoShangouOrderHeaderRow.AMOUNT_SEMANTICS,
                DwdTaobaoShangouOrderHeaderRow.AMOUNT_EVIDENCE,
                DwdTaobaoShangouOrderHeaderRow.JOIN_RULE,
                "v217", "ods-217-task", "ods-217-attempt", "1", "1", DIGEST,
                "vdetail", "ods-detail-task", "ods-detail-attempt", "1", "1", DIGEST);
    }
}
