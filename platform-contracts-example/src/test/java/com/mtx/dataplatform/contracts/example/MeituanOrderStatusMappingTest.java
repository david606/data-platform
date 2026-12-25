package com.mtx.dataplatform.contracts.example;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * {@link MeituanOrderStatusMapping} 的证据纪律测试。
 *
 * <p>核心断言：官方明确列出的值必须映射到确定状态；与官方冲突的 {@code status=2}
 * <b>不得</b>被猜成 {@code PENDING_ACCEPTANCE}，必须映射为 {@code UNVERIFIED} 且证据为 {@code CONFLICT}。</p>
 */
class MeituanOrderStatusMappingTest {

    @Test
    void mapsOfficiallyDocumentedStatusesWithVerifiedEvidence() {
        assertThat(MeituanOrderStatusMapping.map("4"))
                .isEqualTo(new MeituanOrderStatusMapping.Mapped("ACCEPTED",
                        MeituanOrderStatusMapping.EVIDENCE_VERIFIED_OFFICIAL));
        assertThat(MeituanOrderStatusMapping.map("8").orderStatus()).isEqualTo("COMPLETED");
        assertThat(MeituanOrderStatusMapping.map("9").orderStatus()).isEqualTo("CANCELLED");
    }

    @Test
    void conflictingStatusTwoIsMarkedUnverifiedNotGuessed() {
        MeituanOrderStatusMapping.Mapped mapped = MeituanOrderStatusMapping.map("2");

        assertThat(mapped.orderStatus()).isEqualTo("UNVERIFIED");
        assertThat(mapped.evidence()).isEqualTo(MeituanOrderStatusMapping.EVIDENCE_CONFLICT);
        // 明确禁止：不得把未验证的推断固化成业务事实。
        assertThat(mapped.orderStatus()).isNotEqualTo("PENDING_ACCEPTANCE");
    }

    @Test
    void unknownStatusesMapToUnknownWithoutGuessing() {
        assertThat(MeituanOrderStatusMapping.map("99"))
                .isEqualTo(new MeituanOrderStatusMapping.Mapped("UNKNOWN",
                        MeituanOrderStatusMapping.EVIDENCE_UNKNOWN));
        assertThat(MeituanOrderStatusMapping.map("abc").orderStatus()).isEqualTo("UNKNOWN");
    }

    @Test
    void blankRawStatusIsRejected() {
        assertThatThrownBy(() -> MeituanOrderStatusMapping.map(null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> MeituanOrderStatusMapping.map("  "))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void surroundingWhitespaceIsToleratedButValueIsNotAltered() {
        assertThat(MeituanOrderStatusMapping.map(" 4 ").orderStatus()).isEqualTo("ACCEPTED");
    }
}
