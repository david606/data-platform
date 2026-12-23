package com.mtx.dataplatform.contracts.window;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * {@link DwsWindowReference} 的契约测试（E5-01-02 §8.1）。
 *
 * <p>覆盖：合法日期解析、{@code 2026-02-30} 拒绝、非零填充拒绝、多余路径段拒绝、
 * {@code version} 对同一 {@code statDate} 恒定，以及规范化窗口 JSON 的固定形态。</p>
 */
class DwsWindowReferenceTest {

    @Test
    void parsesValidStatDate() {
        DwsWindowReference reference = DwsWindowReference.parse("dws-window://2026-12-23");
        assertThat(reference.statDate()).isEqualTo("2026-12-23");
        assertThat(reference.ref()).isEqualTo("dws-window://2026-12-23");
        assertThat(DwsWindowReference.matches("dws-window://2026-12-23")).isTrue();
    }

    @Test
    void rejectsDateThatDoesNotExistOnTheCalendar() {
        // 正则合法但日历上不存在，必须拒绝：这正是「严格解析」与「只做正则」的区别。
        assertThatThrownBy(() -> DwsWindowReference.parse("dws-window://2026-02-30"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("DWS_WINDOW_REFERENCE_DATE_INVALID");
    }

    @Test
    void rejectsNonZeroPaddedDate() {
        assertThatThrownBy(() -> DwsWindowReference.parse("dws-window://2026-1-1"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("DWS_WINDOW_REFERENCE_UNSUPPORTED");
    }

    @Test
    void rejectsExtraPathSegmentAndUnknownScheme() {
        assertThatThrownBy(() -> DwsWindowReference.parse("dws-window://2026-12-23/extra"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("DWS_WINDOW_REFERENCE_UNSUPPORTED");
        // 无表名段是刻意设计：ref 中不含表名，因此不引入新的表名注入面。
        assertThatThrownBy(() -> DwsWindowReference.parse("dws-window://dwd_meituan_order/2026-12-23"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("DWS_WINDOW_REFERENCE_UNSUPPORTED");
        assertThatThrownBy(() -> DwsWindowReference.parse("ods-row://2026-12-23"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("DWS_WINDOW_REFERENCE_UNSUPPORTED");
        assertThat(DwsWindowReference.matches("dws-window://2026-12-23/extra")).isFalse();
    }

    @Test
    void rejectsBlankAndNull() {
        assertThatThrownBy(() -> DwsWindowReference.parse(null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("DWS_WINDOW_REFERENCE_REQUIRED");
        assertThatThrownBy(() -> DwsWindowReference.parse("   "))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("DWS_WINDOW_REFERENCE_REQUIRED");
    }

    @Test
    void canonicalWindowJsonHasExactlyTwoFieldsInFixedOrder() {
        // 字段顺序固定，用字符串拼接构造：不依赖 ObjectMapper 的字段顺序，
        // 否则摘要会随 Jackson 版本或宿主配置漂移，使已固定的 inputRef.version 失效。
        assertThat(DwsWindowReference.canonicalWindowJson("2026-12-23"))
                .isEqualTo("{\"windowType\":\"STAT_DATE\",\"statDate\":\"2026-12-23\"}");
        assertThat(DwsWindowReference.WINDOW_TYPE_STAT_DATE).isEqualTo("STAT_DATE");
    }

    @Test
    void versionIsStableForSameStatDateAndDiffersAcrossDates() {
        String first = DwsWindowReference.version("2026-12-23");
        String second = DwsWindowReference.version("2026-12-23");
        assertThat(first).isEqualTo(second);
        assertThat(first).matches("[0-9a-f]{64}");
        assertThat(DwsWindowReference.version("2026-12-24")).isNotEqualTo(first);
    }

    @Test
    void versionRefusesIllegalDate() {
        // 不为非法日期产出可用 version：否则一个错误的任务定义会被摘要「合法化」。
        assertThatThrownBy(() -> DwsWindowReference.version("2026-02-30"))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
