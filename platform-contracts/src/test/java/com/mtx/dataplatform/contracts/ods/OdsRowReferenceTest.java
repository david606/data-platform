package com.mtx.dataplatform.contracts.ods;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * {@link OdsRowReference} 的格式与安全校验测试。
 *
 * <p>重点：表名必须在允许列表内，Claim 四元组必须符合字符/数值约束，杜绝把任意表或
 * 拼接字符串带进下游 SELECT。</p>
 */
class OdsRowReferenceTest {

    private static final String VALID =
            "ods-row://ods_meituan_order/task-1/attempt-1/1/1";

    @Test
    void parsesAValidReference() {
        OdsRowReference ref = OdsRowReference.parse(VALID);

        assertThat(ref.table()).isEqualTo("ods_meituan_order");
        assertThat(ref.taskId()).isEqualTo("task-1");
        assertThat(ref.attemptId()).isEqualTo("attempt-1");
        assertThat(ref.fencingToken()).isEqualTo(1L);
        assertThat(ref.claimGeneration()).isEqualTo(1L);
        assertThat(ref.toString()).isEqualTo(VALID);
    }

    @Test
    void formatsAndParsesRoundTrip() {
        String formatted = OdsRowReference.format("ods_meituan_order", "t", "a", 7L, 3L);
        assertThat(OdsRowReference.parse(formatted).fencingToken()).isEqualTo(7L);
    }

    @Test
    void matchesOnlyTheSupportedScheme() {
        assertThat(OdsRowReference.matches(VALID)).isTrue();
        assertThat(OdsRowReference.matches("ingestion-record/x/raw-payload")).isFalse();
        assertThat(OdsRowReference.matches(null)).isFalse();
    }

    @Test
    void rejectsTablesOutsideTheAllowList() {
        // 任意表名必须被拒绝：否则下游可以 SELECT 任何表。
        assertThatThrownBy(() -> OdsRowReference.parse("ods-row://information_schema/t/a/1/1"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("TABLE_NOT_ALLOWED");
        assertThatThrownBy(() -> OdsRowReference.parse("ods-row://ods_payment_poc/t/a/1/1"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("TABLE_NOT_ALLOWED");
    }

    @Test
    void rejectsMalformedIdentitiesAndNumbers() {
        assertThatThrownBy(() -> OdsRowReference.parse("ods-row://ods_meituan_order//a/1/1"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> OdsRowReference.parse("ods-row://ods_meituan_order/t/a/0/1"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> OdsRowReference.parse("ods-row://ods_meituan_order/t/a/1/-1"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> OdsRowReference.parse("ods-row://ods_meituan_order/t/a/1"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void rejectsNullOrBlank() {
        assertThatThrownBy(() -> OdsRowReference.parse(null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> OdsRowReference.parse("   "))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void physicalLocatorMatchesDorisFiveSegmentShape() {
        assertThat(OdsRowReference.parse(VALID).physicalLocator())
                .isEqualTo("doris://data_platform_poc/ods_meituan_order/task-1/attempt-1/1/1");
    }
}
