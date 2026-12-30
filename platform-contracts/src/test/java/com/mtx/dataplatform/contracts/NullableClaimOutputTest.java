package com.mtx.dataplatform.contracts;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 验证 B1「真正的 NULL」新增入口：{@link ClaimOutputContentParser#parseSingleRowWithNullables}
 * 与 {@link ClaimRowCanonicalizer#canonicalBytesNullable}。
 *
 * <p>这些测试专门锁住三件容易混淆的事：</p>
 * <ol>
 *   <li><b>NULL 与空串区分</b>：可空列的 {@code null} / {@code ""} 解析为 {@code null}，
 *       而非可空列仍拒绝；</li>
 *   <li><b>NULL 与字段缺失区分</b>：字段完全缺失仍然报错，不会被当成 NULL；</li>
 *   <li><b>既有入口不变</b>：{@code parseSingleRow} 与 {@code canonicalBytes} 的行为
 *       一字未改，已发布摘要零影响。</li>
 * </ol>
 */
class NullableClaimOutputTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final List<String> COLUMNS = List.of("order_id", "amount", "note");
    private static final Set<String> NULLABLE = Set.of("amount", "note");

    private static String content(String amountJson, String noteJson) {
        return "{\"output_type\":\"SAMPLE_V1\",\"rows\":[{\"order_id\":\"O-1\","
                + "\"amount\":" + amountJson + ",\"note\":" + noteJson + "}]}";
    }

    // ---------------------------------------------------------------- 解析

    @Test
    void shouldParseMultipleRowsWithoutRelaxingSingleRowEntry() {
        String content = "{\"output_type\":\"SAMPLE_V1\",\"rows\":["
                + "{\"order_id\":\"O-1\",\"amount\":\"1\",\"note\":null},"
                + "{\"order_id\":\"O-2\",\"amount\":null,\"note\":\"n\"}]}";
        List<Map<String, String>> rows = ClaimOutputContentParser.parseRowsWithNullables(
                MAPPER, content, "SAMPLE_V1", COLUMNS, NULLABLE, "SAMPLE");
        assertThat(rows).hasSize(2);
        assertThat(rows.get(0).get("order_id")).isEqualTo("O-1");
        assertThat(rows.get(1).get("amount")).isNull();
        assertThatThrownBy(() -> ClaimOutputContentParser.parseSingleRowWithNullables(
                MAPPER, content, "SAMPLE_V1", COLUMNS, NULLABLE, "SAMPLE"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void shouldMapJsonNullToNullForDeclaredNullableColumn() {
        Map<String, String> values = ClaimOutputContentParser.parseSingleRowWithNullables(
                MAPPER, content("null", "\"x\""), "SAMPLE_V1", COLUMNS, NULLABLE, "SAMPLE");

        assertThat(values).containsEntry("amount", null);
        assertThat(values).containsEntry("note", "x");
        assertThat(values).containsEntry("order_id", "O-1");
    }

    @Test
    void shouldMapEmptyAndBlankTextToNullOnlyForNullableColumn() {
        Map<String, String> empty = ClaimOutputContentParser.parseSingleRowWithNullables(
                MAPPER, content("\"\"", "\"x\""), "SAMPLE_V1", COLUMNS, NULLABLE, "SAMPLE");
        assertThat(empty).containsEntry("amount", null);

        Map<String, String> blank = ClaimOutputContentParser.parseSingleRowWithNullables(
                MAPPER, content("\"   \"", "\"x\""), "SAMPLE_V1", COLUMNS, NULLABLE, "SAMPLE");
        assertThat(blank).containsEntry("amount", null);
    }

    @Test
    void shouldStillRejectNullForNonNullableColumn() {
        // order_id 不在可空集合内：显式 null 必须被拒绝，不能静默变成空值。
        String withNullOrderId = """
                {"output_type":"SAMPLE_V1","rows":[{"order_id":null,"amount":"1","note":"x"}]}
                """;
        assertThatThrownBy(() -> ClaimOutputContentParser.parseSingleRowWithNullables(
                MAPPER, withNullOrderId, "SAMPLE_V1", COLUMNS, NULLABLE, "SAMPLE"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("SAMPLE_OUTPUT_ROW_FIELD_REQUIRED:order_id");
    }

    @Test
    void shouldRejectMissingFieldEvenWhenColumnIsNullable() {
        // 字段缺失 ≠ 字段为 null：缺失必须报错，否则上游漏字段会被当成合法空值。
        String missingAmount = """
                {"output_type":"SAMPLE_V1","rows":[{"order_id":"O-1","note":"x"}]}
                """;
        assertThatThrownBy(() -> ClaimOutputContentParser.parseSingleRowWithNullables(
                MAPPER, missingAmount, "SAMPLE_V1", COLUMNS, NULLABLE, "SAMPLE"))
                // 列数不符先被行结构校验拦下，这本身就是「缺失被拒绝」的证据。
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("SAMPLE_OUTPUT_ROW_SCHEMA_INVALID");
    }

    @Test
    void shouldRejectNullableDeclarationForUnknownColumn() {
        assertThatThrownBy(() -> ClaimOutputContentParser.parseSingleRowWithNullables(
                MAPPER, content("null", "\"x\""), "SAMPLE_V1", COLUMNS,
                Set.of("not_a_column"), "SAMPLE"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("SAMPLE_NULLABLE_COLUMN_NOT_DECLARED:not_a_column");
    }

    @Test
    void shouldKeepExistingStrictEntryUnchanged() {
        // 既有入口对同一份「可空正文」仍然拒绝：证明未放宽已发布数据集的解析口径。
        assertThatThrownBy(() -> ClaimOutputContentParser.parseSingleRow(
                MAPPER, content("null", "\"x\""), "SAMPLE_V1", COLUMNS, "SAMPLE"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("SAMPLE_OUTPUT_ROW_FIELD_REQUIRED:amount");
    }

    // ---------------------------------------------------------------- 规范化

    @Test
    void shouldEncodeNullWithMinusOneLengthPrefix() {
        byte[] encoded = ClaimRowCanonicalizer.canonicalBytesNullable(
                java.util.Arrays.asList("a", null, ""));

        // "a" → 长度 1 + 1 字节；null → -1（4 字节，无内容）；"" → 长度 0（4 字节）
        assertThat(encoded).hasSize(4 + 1 + 4 + 4);
        assertThat(encoded[3]).isEqualTo((byte) 1);
        assertThat(encoded[4]).isEqualTo((byte) 'a');
        // 第二个字段的长度前缀是 -1
        assertThat(new java.math.BigInteger(encoded, 5, 4)).isEqualTo(java.math.BigInteger.valueOf(-1));
        // 第三个字段（空串）的长度前缀是 0
        assertThat(new java.math.BigInteger(encoded, 9, 4)).isEqualTo(java.math.BigInteger.ZERO);
    }

    @Test
    void shouldProduceStableAndDistinctDigests() {
        String first = ClaimRowCanonicalizer.contentDigestNullable(java.util.Arrays.asList("a", null, "c"));
        String again = ClaimRowCanonicalizer.contentDigestNullable(java.util.Arrays.asList("a", null, "c"));
        assertThat(first).isEqualTo(again).matches("[0-9a-f]{64}");

        // NULL 与空串必须产生不同摘要，否则「未提供」与「提供空值」无法区分。
        assertThat(first).isNotEqualTo(
                ClaimRowCanonicalizer.contentDigestNullable(List.of("a", "", "c")));
        // NULL 与任意哨兵文本也必须不同。
        assertThat(first).isNotEqualTo(
                ClaimRowCanonicalizer.contentDigestNullable(List.of("a", "NULL", "c")));
    }

    @Test
    void shouldNotChangeExistingCanonicalBytesForNonNullValues() {
        List<String> values = List.of("a", "b", "c");
        assertThat(ClaimRowCanonicalizer.canonicalBytesNullable(values))
                .isEqualTo(ClaimRowCanonicalizer.canonicalBytes(values));
    }

    @Test
    void existingCanonicalizerShouldStillRejectNull() {
        assertThatThrownBy(() -> ClaimRowCanonicalizer.canonicalBytes(java.util.Arrays.asList("a", null)))
                .isInstanceOf(NullPointerException.class);
    }
}
