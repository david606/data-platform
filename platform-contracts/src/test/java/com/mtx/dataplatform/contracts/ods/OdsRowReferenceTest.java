package com.mtx.dataplatform.contracts.ods;

import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * {@link OdsRowReference} 的格式与安全校验测试。
 *
 * <p>重点：表名必须在调用方传入的允许列表内，Claim 四元组必须符合字符/数值约束，
 * 杜绝把任意表或拼接字符串带进下游 SELECT。允许列表为 {@code null} 或空时失败关闭。</p>
 */
class OdsRowReferenceTest {

    private static final String VALID =
            "ods-row://ods_meituan_order/task-1/attempt-1/1/1";

    private static final Set<String> MEITUAN_ONLY = Set.of("ods_meituan_order");

    @Test
    void parsesAValidReferenceWhenTableIsDeclared() {
        OdsRowReference ref = OdsRowReference.parse(VALID, MEITUAN_ONLY);

        assertThat(ref.table()).isEqualTo("ods_meituan_order");
        assertThat(ref.taskId()).isEqualTo("task-1");
        assertThat(ref.attemptId()).isEqualTo("attempt-1");
        assertThat(ref.fencingToken()).isEqualTo(1L);
        assertThat(ref.claimGeneration()).isEqualTo(1L);
        assertThat(ref.toString()).isEqualTo(VALID);
    }

    @Test
    void parsesANonMeituanTableWhenDeclared() {
        String other = "ods-row://ods_other_source_order/task-1/attempt-1/1/1";
        OdsRowReference ref = OdsRowReference.parse(other, Set.of("ods_other_source_order"));

        assertThat(ref.table()).isEqualTo("ods_other_source_order");
        assertThat(ref.toString()).isEqualTo(other);
    }

    @Test
    void formatsAndParsesRoundTrip() {
        String formatted = OdsRowReference.format("ods_meituan_order", "t", "a", 7L, 3L);
        assertThat(OdsRowReference.parse(formatted, MEITUAN_ONLY).fencingToken()).isEqualTo(7L);
    }

    @Test
    void matchesOnlyTheSupportedScheme() {
        assertThat(OdsRowReference.matches(VALID)).isTrue();
        assertThat(OdsRowReference.matches("ingestion-record/x/raw-payload")).isFalse();
        assertThat(OdsRowReference.matches(null)).isFalse();
    }

    @Test
    void rejectsTablesOutsideTheAllowList() {
        assertThatThrownBy(() -> OdsRowReference.parse(
                "ods-row://information_schema/t/a/1/1", MEITUAN_ONLY))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("TABLE_NOT_ALLOWED");
        assertThatThrownBy(() -> OdsRowReference.parse(
                "ods-row://ods_payment_poc/t/a/1/1", MEITUAN_ONLY))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("TABLE_NOT_ALLOWED");
        assertThatThrownBy(() -> OdsRowReference.parse(VALID, Set.of("ods_other_source_order")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("TABLE_NOT_ALLOWED");
    }

    @Test
    void rejectsMeituanTableWhenAllowListIsNullOrEmpty() {
        assertThatThrownBy(() -> OdsRowReference.parse(VALID, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("TABLE_NOT_ALLOWED");
        assertThatThrownBy(() -> OdsRowReference.parse(VALID, Set.of()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("TABLE_NOT_ALLOWED");
    }

    @Test
    void rejectsMalformedIdentitiesAndNumbersWithFormatError() {
        assertThatThrownBy(() -> OdsRowReference.parse(
                "ods-row://ods_meituan_order//a/1/1", MEITUAN_ONLY))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("ODS_ROW_REFERENCE_UNSUPPORTED");
        assertThatThrownBy(() -> OdsRowReference.parse(
                "ods-row://ods_meituan_order/t/a/0/1", MEITUAN_ONLY))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("ODS_ROW_REFERENCE_UNSUPPORTED");
        assertThatThrownBy(() -> OdsRowReference.parse(
                "ods-row://ods_meituan_order/t/a/1/-1", MEITUAN_ONLY))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("ODS_ROW_REFERENCE_UNSUPPORTED");
        assertThatThrownBy(() -> OdsRowReference.parse(
                "ods-row://ods_meituan_order/t/a/1", MEITUAN_ONLY))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("ODS_ROW_REFERENCE_UNSUPPORTED");
    }

    @Test
    void rejectsNullOrBlank() {
        assertThatThrownBy(() -> OdsRowReference.parse(null, MEITUAN_ONLY))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("ODS_ROW_REFERENCE_REQUIRED");
        assertThatThrownBy(() -> OdsRowReference.parse("   ", MEITUAN_ONLY))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("ODS_ROW_REFERENCE_REQUIRED");
    }

    @Test
    void physicalLocatorMatchesDorisFiveSegmentShape() {
        assertThat(OdsRowReference.parse(VALID, MEITUAN_ONLY).physicalLocator())
                .isEqualTo("doris://data_platform_poc/ods_meituan_order/task-1/attempt-1/1/1");
    }
}
