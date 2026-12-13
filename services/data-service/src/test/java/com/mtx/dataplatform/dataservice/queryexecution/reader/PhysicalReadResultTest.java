package com.mtx.dataplatform.dataservice.queryexecution.reader;

import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PhysicalReadResultTest {

    @Test
    void shouldAllowAnEmptyResultWithZeroTotalRows() {
        var result = new PhysicalReadResult(List.of(), 0);

        assertThat(result.rows()).isEmpty();
        assertThat(result.totalRows()).isZero();
    }

    @Test
    void shouldRejectRowsWhenTotalRowCountIsSmallerThanThePage() {
        assertThatThrownBy(() -> new PhysicalReadResult(
                List.of(Map.of("field.id", "A")), 0))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("invalid read result counts");
    }

    @Test
    void shouldRejectNullRowElementsExplicitly() {
        assertThatThrownBy(() -> new PhysicalReadResult(
                Arrays.asList((Map<String, Object>) null), 1))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("read result rows must not contain null elements");
    }

    @Test
    void shouldKeepRowsAndFieldMapsImmutableWhileAllowingNullFieldValues() {
        var row = new java.util.LinkedHashMap<String, Object>();
        row.put("field.id", "A");
        row.put("field.optional", null);
        var result = new PhysicalReadResult(List.of(row), 1);

        assertThat(result.rows()).hasSize(1);
        assertThat(result.rows().get(0)).containsEntry("field.id", "A").containsKey("field.optional");
        assertThat(result.rows().get(0).get("field.optional")).isNull();
        assertThatThrownBy(() -> result.rows().add(Map.of()))
                .isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> result.rows().get(0).put("field.other", "B"))
                .isInstanceOf(UnsupportedOperationException.class);
    }
}
