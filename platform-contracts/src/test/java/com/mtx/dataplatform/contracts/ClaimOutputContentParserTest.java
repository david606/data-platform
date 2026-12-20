package com.mtx.dataplatform.contracts;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 验证单行输出正文的严格解析口径。
 *
 * <p>这些规则同时约束「新增业务输出类型」的正文格式：新增类型必须复用本解析器，
 * 不能各自放宽 JSON 结构，否则写入端与验证端会出现不同的事实认定。</p>
 */
class ClaimOutputContentParserTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final List<String> COLUMNS = List.of("order_id", "amount");

    @Test
    void shouldParseOneRowInDeclaredColumnOrder() {
        String content = """
                {"output_type":"SAMPLE_V1","rows":[{"order_id":"O-1","amount":"12.50"}]}
                """;

        Map<String, String> values = ClaimOutputContentParser.parseSingleRow(
                MAPPER, content, "SAMPLE_V1", COLUMNS, "SAMPLE");

        assertThat(values).containsExactly(
                Map.entry("order_id", "O-1"),
                Map.entry("amount", "12.50"));
        assertThat(values.keySet()).containsExactlyElementsOf(COLUMNS);
    }

    @Test
    void shouldRejectInvalidJson() {
        assertThatThrownBy(() -> ClaimOutputContentParser.parseSingleRow(
                MAPPER, "not-json", "SAMPLE_V1", COLUMNS, "SAMPLE"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("SAMPLE_OUTPUT_INVALID_JSON");
    }

    @Test
    void shouldRejectExtraRootField() {
        String content = """
                {"output_type":"SAMPLE_V1","rows":[],"extra":1}
                """;
        assertThatThrownBy(() -> ClaimOutputContentParser.parseSingleRow(
                MAPPER, content, "SAMPLE_V1", COLUMNS, "SAMPLE"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("SAMPLE_OUTPUT_SCHEMA_INVALID");
    }

    @Test
    void shouldRejectMismatchedOutputType() {
        String content = """
                {"output_type":"OTHER_V1","rows":[{"order_id":"O-1","amount":"1"}]}
                """;
        assertThatThrownBy(() -> ClaimOutputContentParser.parseSingleRow(
                MAPPER, content, "SAMPLE_V1", COLUMNS, "SAMPLE"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("SAMPLE_OUTPUT_TYPE_MISMATCH");
    }

    @Test
    void shouldRejectEmptyOrMultipleRows() {
        String emptyRows = """
                {"output_type":"SAMPLE_V1","rows":[]}
                """;
        assertThatThrownBy(() -> ClaimOutputContentParser.parseSingleRow(
                MAPPER, emptyRows, "SAMPLE_V1", COLUMNS, "SAMPLE"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("SAMPLE_OUTPUT_MUST_CONTAIN_EXACTLY_ONE_ROW");

        String twoRows = """
                {"output_type":"SAMPLE_V1","rows":[{"order_id":"A","amount":"1"},{"order_id":"B","amount":"2"}]}
                """;
        assertThatThrownBy(() -> ClaimOutputContentParser.parseSingleRow(
                MAPPER, twoRows, "SAMPLE_V1", COLUMNS, "SAMPLE"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("SAMPLE_OUTPUT_MUST_CONTAIN_EXACTLY_ONE_ROW");
    }

    @Test
    void shouldRejectRowWithUnexpectedColumnCount() {
        String content = """
                {"output_type":"SAMPLE_V1","rows":[{"order_id":"O-1"}]}
                """;
        assertThatThrownBy(() -> ClaimOutputContentParser.parseSingleRow(
                MAPPER, content, "SAMPLE_V1", COLUMNS, "SAMPLE"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("SAMPLE_OUTPUT_ROW_SCHEMA_INVALID");
    }

    @Test
    void shouldRejectBlankOrNonTextualFieldValues() {
        String blank = """
                {"output_type":"SAMPLE_V1","rows":[{"order_id":"  ","amount":"1"}]}
                """;
        assertThatThrownBy(() -> ClaimOutputContentParser.parseSingleRow(
                MAPPER, blank, "SAMPLE_V1", COLUMNS, "SAMPLE"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("SAMPLE_OUTPUT_ROW_FIELD_REQUIRED:order_id");

        String numeric = """
                {"output_type":"SAMPLE_V1","rows":[{"order_id":"O-1","amount":12.5}]}
                """;
        assertThatThrownBy(() -> ClaimOutputContentParser.parseSingleRow(
                MAPPER, numeric, "SAMPLE_V1", COLUMNS, "SAMPLE"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("SAMPLE_OUTPUT_ROW_FIELD_REQUIRED:amount");
    }
}
