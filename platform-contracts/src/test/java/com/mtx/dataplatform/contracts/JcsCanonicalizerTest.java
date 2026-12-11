package com.mtx.dataplatform.contracts;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Golden vectors cover JCS ordering, primitive serialization, Unicode preservation and I-JSON rejection. */
class JcsCanonicalizerTest {
    @Test
    void shouldCanonicalizePropertyOrderNumbersNullUnicodeAndArrayOrder() {
        String input = """
                {"z":1.0,"a":-0,"n":null,"text":"é","arr":[3,2,1]}
                """;

        assertThat(JcsCanonicalizer.canonicalize(input))
                .isEqualTo("{\"a\":0,\"arr\":[3,2,1],\"n\":null,\"text\":\"é\",\"z\":1}");
    }

    @Test
    void shouldPreserveUnicodeCodePointsWithoutNormalization() {
        String composed = JcsCanonicalizer.canonicalize("{\"value\":\"é\"}");
        String decomposed = JcsCanonicalizer.canonicalize("{\"value\":\"e\\u0301\"}");

        assertThat(composed).isEqualTo("{\"value\":\"é\"}");
        assertThat(decomposed).isEqualTo("{\"value\":\"é\"}");
        assertThat(composed).isNotEqualTo(decomposed);
    }

    @Test
    void shouldRejectDuplicatePropertiesEvenWhenFirstValueIsNull() {
        assertThatThrownBy(() -> JcsCanonicalizer.canonicalize("{\"value\":null,\"value\":1}"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("Contract JSON is not valid JCS input");
    }

    @Test
    void shouldRejectUnpairedUnicodeSurrogates() {
        assertThatThrownBy(() -> JcsCanonicalizer.canonicalize("{\"value\":\"\\uD800\"}"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void shouldRejectIntegersOutsideTheIJsonSafeRange() {
        assertThatThrownBy(() -> JcsCanonicalizer.canonicalize("{\"value\":9007199254740992}"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("Contract JSON number is outside the I-JSON safe range");
    }

    @Test
    void shouldRejectNonObjectRoot() {
        assertThatThrownBy(() -> JcsCanonicalizer.canonicalize("[1,2,3]"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("JCS contract input must be a JSON object");
    }
}
