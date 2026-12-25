package com.mtx.dataplatform.contracts.example;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * {@link MeituanOrderStatusDimension} 的维度语义测试。
 *
 * <p><b>关键覆盖</b>：官方值给出官方文字说明且可用；{@code status=2} 必须标记为冲突、
 * 不可用，且说明中不得出现任何业务推断；未知值保守处理。</p>
 */
class MeituanOrderStatusDimensionTest {

    @Test
    void officialStatusesAreUsableAndDescribedByOfficialText() {
        assertThat(MeituanOrderStatusDimension.describe("4"))
                .extracting(MeituanOrderStatusDimension.Dimension::orderStatus,
                        MeituanOrderStatusDimension.Dimension::statusMappingEvidence,
                        MeituanOrderStatusDimension.Dimension::businessUsable)
                .containsExactly("ACCEPTED", "VERIFIED_OFFICIAL", true);
        assertThat(MeituanOrderStatusDimension.describe("4").statusDescription())
                .contains("商家已接单");

        assertThat(MeituanOrderStatusDimension.describe("8").orderStatus()).isEqualTo("COMPLETED");
        assertThat(MeituanOrderStatusDimension.describe("8").businessUsable()).isTrue();
        assertThat(MeituanOrderStatusDimension.describe("9").orderStatus()).isEqualTo("CANCELLED");
        assertThat(MeituanOrderStatusDimension.describe("9").businessUsable()).isTrue();
    }

    @Test
    void conflictingStatusTwoIsNotUsableAndNeverDescribedAsAPendingState() {
        MeituanOrderStatusDimension.Dimension dimension = MeituanOrderStatusDimension.describe("2");

        assertThat(dimension.rawStatus()).isEqualTo("2");
        assertThat(dimension.orderStatus()).isEqualTo("UNVERIFIED");
        assertThat(dimension.statusMappingEvidence()).isEqualTo("CONFLICT");
        assertThat(dimension.businessUsable()).isFalse();

        // 明确禁止：说明文字不得把未验证推断写成业务事实。
        assertThat(dimension.statusDescription())
                .contains("未确认")
                .doesNotContain("待接单")
                .doesNotContain("PENDING_ACCEPTANCE");
    }

    @Test
    void unknownStatusIsConservativelyUnusable() {
        MeituanOrderStatusDimension.Dimension dimension = MeituanOrderStatusDimension.describe("77");

        assertThat(dimension.orderStatus()).isEqualTo("UNKNOWN");
        assertThat(dimension.statusMappingEvidence()).isEqualTo("UNKNOWN");
        assertThat(dimension.businessUsable()).isFalse();
        assertThat(dimension.statusDescription()).contains("未知");
    }

    @Test
    void businessUsableIsDerivedFromEvidenceOnly() {
        assertThat(MeituanOrderStatusDimension.isBusinessUsable("VERIFIED_OFFICIAL")).isTrue();
        assertThat(MeituanOrderStatusDimension.isBusinessUsable("CONFLICT")).isFalse();
        assertThat(MeituanOrderStatusDimension.isBusinessUsable("UNKNOWN")).isFalse();
    }

    @Test
    void blankRawStatusIsRejected() {
        assertThatThrownBy(() -> MeituanOrderStatusDimension.describe("  "))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> MeituanOrderStatusDimension.describe(null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void rawStatusIsTrimmedButNotNormalizedAway() {
        assertThat(MeituanOrderStatusDimension.describe(" 4 ").rawStatus()).isEqualTo("4");
    }
}
