package com.mtx.dataplatform.contracts.poc;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class OdsOrderPocRowTest {

    private static OdsOrderPocRow row(String inputRef) {
        return new OdsOrderPocRow(
                "task-1", "attempt-1", 7, 3, "ORDER-1",
                inputRef, "v1", "application/json", "a".repeat(64));
    }

    @Test
    void canonicalDigestIsStableAndUsesAllPhysicalColumns() {
        OdsOrderPocRow first = row("ingestion/record-1");
        OdsOrderPocRow retry = row("ingestion/record-1");
        OdsOrderPocRow changed = row("ingestion/record-2");

        assertThat(first.canonicalBytes()).isEqualTo(retry.canonicalBytes());
        assertThat(first.contentDigest()).isEqualTo(retry.contentDigest());
        assertThat(first.contentDigest()).isNotEqualTo(changed.contentDigest());
        assertThat(first.canonicalBytes()).hasSizeGreaterThan(0);
        assertThat(OdsOrderPocRow.schemaDigest()).matches("[0-9a-f]{64}");
    }

    @Test
    void rejectsUnsafeClaimIdentityAndInvalidPayloadDigest() {
        assertThatThrownBy(() -> new OdsOrderPocRow(
                "task/1", "attempt-1", 7, 3, "ORDER-1",
                "ref", "v1", "application/json", "a".repeat(64)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new OdsOrderPocRow(
                "task-1", "attempt-1", 7, 3, "ORDER-1",
                "ref", "v1", "application/json", "A".repeat(64)))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
