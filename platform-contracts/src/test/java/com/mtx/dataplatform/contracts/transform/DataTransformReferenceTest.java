package com.mtx.dataplatform.contracts.transform;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DataTransformReferenceTest {

    @Test
    void parsesValidCommand() {
        DataTransformReference reference = DataTransformReference.parse(
                "data-transform://taobao-shangou-order-header/8097180360010136914");
        assertThat(reference.transformId()).isEqualTo("taobao-shangou-order-header");
        assertThat(reference.orderId()).isEqualTo("8097180360010136914");
        assertThat(DataTransformReference.matches(reference.ref())).isTrue();
    }

    @Test
    void canonicalJsonHasExactlyTwoFieldsInFixedOrder() {
        assertThat(DataTransformReference.canonicalCommandJson(
                "taobao-shangou-order-header", "ORDER-1"))
                .isEqualTo("{\"transformId\":\"taobao-shangou-order-header\",\"orderId\":\"ORDER-1\"}");
    }

    @Test
    void versionIsStable() {
        String first = DataTransformReference.version("taobao-shangou-order-header", "A");
        assertThat(first).isEqualTo(DataTransformReference.version("taobao-shangou-order-header", "A"));
        assertThat(first).matches("[0-9a-f]{64}");
        assertThat(DataTransformReference.version("taobao-shangou-order-header", "B")).isNotEqualTo(first);
    }

    @Test
    void rejectsBlankUppercaseTransformIdAndExtraSegment() {
        assertThatThrownBy(() -> DataTransformReference.parse(null))
                .hasMessageContaining("DATA_TRANSFORM_REFERENCE_REQUIRED");
        assertThatThrownBy(() -> DataTransformReference.parse(
                "data-transform://TAOBAO/ORDER-1"))
                .hasMessageContaining("DATA_TRANSFORM_REFERENCE_UNSUPPORTED");
        assertThatThrownBy(() -> DataTransformReference.parse(
                "data-transform://taobao-shangou-order-header/ORDER-1/extra"))
                .hasMessageContaining("DATA_TRANSFORM_REFERENCE_UNSUPPORTED");
    }
}
