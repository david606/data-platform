package com.mtx.dataplatform.contracts;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 解析 {@code {"output_type": "...", "rows": [ {...} ]}} 形式的单行输出正文。
 *
 * <p>用途：所有「按 Claim 身份隔离的单行输出类型」共用同一份严格解析规则，避免每种业务类型
 * 各写一份 JSON 校验而出现口径差异。规则刻意保持最小且显式：</p>
 * <ol>
 *   <li>根节点必须是 object，且恰好只有 {@code output_type} 与 {@code rows} 两个字段；</li>
 *   <li>{@code output_type} 必须与声明的输出类型精确相等；</li>
 *   <li>{@code rows} 必须是恰好包含一个 object 的数组；</li>
 *   <li>业务行必须恰好包含声明声明的全部业务列，不接受多余或缺失字段。</li>
 * </ol>
 *
 * <p>这是有意的窄契约，不是通用 Schema 框架：它只服务首期 POC 的「一行一个 Claim」语义。
 * 若未来需要多行或可选字段，应新增独立解析入口，而不是放宽本类并影响已发布数据。
 * 多行批次走 {@link #parseRowsWithNullables}，不改变单行入口。</p>
 */
public final class ClaimOutputContentParser {

    private ClaimOutputContentParser() {
    }

    /**
     * 解析单行业务输出。
     *
     * @param mapper        调用方的 ObjectMapper
     * @param outputContent Executor 产出的完整正文
     * @param outputType    期望的 {@code output_type}
     * @param businessColumns 业务列名（不含 Claim 四元组），顺序与返回 Map 的遍历顺序一致
     * @param errorCodePrefix 错误码前缀，例如 {@code ODS_PAYMENT}，用于区分不同业务类型的失败
     * @return 按业务列名索引的字段值；所有值均为非空白文本
     */
    public static Map<String, String> parseSingleRow(
            ObjectMapper mapper,
            String outputContent,
            String outputType,
            List<String> businessColumns,
            String errorCodePrefix
    ) {
        return parseSingleRowWithNullables(
                mapper, outputContent, outputType, businessColumns, Set.of(), errorCodePrefix);
    }

    /**
     * 解析单行业务输出，允许声明为可空的列取真正 NULL。
     *
     * <p><b>为什么必须新增入口而不是放宽 {@link #parseSingleRow}</b>：既有入口的严格性
     * （每列存在 + 文本 + 非空白）已被已发布数据集依赖。放宽它会让「空串」与「缺失」
     * 静默变成 NULL，改变已发布数据的读取语义。</p>
     *
     * <p>可空列的取值规则（易误解，必须区分三者）：</p>
     * <ul>
     *   <li>JSON {@code null} → NULL；</li>
     *   <li>JSON {@code ""} 或纯空白文本 → NULL；</li>
     *   <li>字段完全缺失 → 仍按「缺失」拒绝，不静默当 NULL。</li>
     * </ul>
     * <p>因此「字段没写」与「字段写了 null」不会被混为一谈，避免上游漏字段被当成合法空值。</p>
     *
     * @param nullableColumns 允许为 NULL 的业务列名；集合外的列仍要求存在、文本、非空白
     */
    public static Map<String, String> parseSingleRowWithNullables(
            ObjectMapper mapper,
            String outputContent,
            String outputType,
            List<String> businessColumns,
            Set<String> nullableColumns,
            String errorCodePrefix
    ) {
        Objects.requireNonNull(mapper, "mapper");
        Objects.requireNonNull(outputType, "outputType");
        Objects.requireNonNull(businessColumns, "businessColumns");
        Objects.requireNonNull(nullableColumns, "nullableColumns");
        Objects.requireNonNull(errorCodePrefix, "errorCodePrefix");
        if (businessColumns.isEmpty()) {
            throw new IllegalArgumentException(errorCodePrefix + "_OUTPUT_COLUMNS_REQUIRED");
        }
        // 可空声明只能指向本类型的业务列，否则是声明错误而不是数据错误。
        List<String> unknownNullable = nullableColumns.stream()
                .filter(column -> !businessColumns.contains(column))
                .sorted()
                .toList();
        if (!unknownNullable.isEmpty()) {
            throw new IllegalArgumentException(errorCodePrefix
                    + "_NULLABLE_COLUMN_NOT_DECLARED:" + String.join(",", unknownNullable));
        }

        final JsonNode root;
        try {
            root = mapper.readTree(outputContent);
        } catch (IOException exception) {
            throw new IllegalArgumentException(errorCodePrefix + "_OUTPUT_INVALID_JSON", exception);
        }
        if (root == null || !root.isObject()) {
            throw new IllegalArgumentException(errorCodePrefix + "_OUTPUT_OBJECT_REQUIRED");
        }
        if (root.size() != 2) {
            throw new IllegalArgumentException(errorCodePrefix + "_OUTPUT_SCHEMA_INVALID");
        }
        JsonNode declaredType = root.get("output_type");
        if (declaredType == null || !declaredType.isTextual()
                || !outputType.equals(declaredType.textValue())) {
            throw new IllegalArgumentException(errorCodePrefix + "_OUTPUT_TYPE_MISMATCH");
        }
        JsonNode rows = root.get("rows");
        if (rows == null || !rows.isArray() || rows.size() != 1 || !rows.get(0).isObject()) {
            throw new IllegalArgumentException(errorCodePrefix + "_OUTPUT_MUST_CONTAIN_EXACTLY_ONE_ROW");
        }
        JsonNode row = rows.get(0);
        if (row.size() != businessColumns.size()) {
            throw new IllegalArgumentException(errorCodePrefix + "_OUTPUT_ROW_SCHEMA_INVALID");
        }

        Map<String, String> values = new LinkedHashMap<>();
        List<String> missing = new ArrayList<>();
        for (String column : businessColumns) {
            JsonNode value = row.get(column);
            // 字段缺失与显式 null 是两件事：缺失仍然拒绝。
            if (value == null) {
                missing.add(column);
                continue;
            }
            boolean nullable = nullableColumns.contains(column);
            if (value.isNull()) {
                if (!nullable) {
                    missing.add(column);
                    continue;
                }
                values.put(column, null);
                continue;
            }
            if (!value.isTextual()) {
                missing.add(column);
                continue;
            }
            String text = value.textValue();
            if (text.isBlank()) {
                if (!nullable) {
                    missing.add(column);
                    continue;
                }
                values.put(column, null);
                continue;
            }
            values.put(column, text);
        }
        if (!missing.isEmpty()) {
            throw new IllegalArgumentException(errorCodePrefix + "_OUTPUT_ROW_FIELD_REQUIRED:" + String.join(",", missing));
        }
        return values;
    }

    /**
     * 解析同一 Claim 下的多行业务输出。
     *
     * <p>不放宽 {@link #parseSingleRowWithNullables}：既有单行类型仍要求恰好一行。
     * 本入口要求 {@code rows} 为至少包含一个 object 的数组，每行字段规则与可空单行入口相同。</p>
     */
    public static List<Map<String, String>> parseRowsWithNullables(
            ObjectMapper mapper,
            String outputContent,
            String outputType,
            List<String> businessColumns,
            Set<String> nullableColumns,
            String errorCodePrefix
    ) {
        Objects.requireNonNull(mapper, "mapper");
        Objects.requireNonNull(outputType, "outputType");
        Objects.requireNonNull(businessColumns, "businessColumns");
        Objects.requireNonNull(nullableColumns, "nullableColumns");
        Objects.requireNonNull(errorCodePrefix, "errorCodePrefix");
        if (businessColumns.isEmpty()) {
            throw new IllegalArgumentException(errorCodePrefix + "_OUTPUT_COLUMNS_REQUIRED");
        }
        List<String> unknownNullable = nullableColumns.stream()
                .filter(column -> !businessColumns.contains(column))
                .sorted()
                .toList();
        if (!unknownNullable.isEmpty()) {
            throw new IllegalArgumentException(errorCodePrefix
                    + "_NULLABLE_COLUMN_NOT_DECLARED:" + String.join(",", unknownNullable));
        }

        final JsonNode root;
        try {
            root = mapper.readTree(outputContent);
        } catch (IOException exception) {
            throw new IllegalArgumentException(errorCodePrefix + "_OUTPUT_INVALID_JSON", exception);
        }
        if (root == null || !root.isObject()) {
            throw new IllegalArgumentException(errorCodePrefix + "_OUTPUT_OBJECT_REQUIRED");
        }
        if (root.size() != 2) {
            throw new IllegalArgumentException(errorCodePrefix + "_OUTPUT_SCHEMA_INVALID");
        }
        JsonNode declaredType = root.get("output_type");
        if (declaredType == null || !declaredType.isTextual()
                || !outputType.equals(declaredType.textValue())) {
            throw new IllegalArgumentException(errorCodePrefix + "_OUTPUT_TYPE_MISMATCH");
        }
        JsonNode rows = root.get("rows");
        if (rows == null || !rows.isArray() || rows.isEmpty()) {
            throw new IllegalArgumentException(errorCodePrefix + "_OUTPUT_MUST_CONTAIN_ROWS");
        }
        List<Map<String, String>> parsed = new ArrayList<>();
        for (JsonNode row : rows) {
            if (row == null || !row.isObject()) {
                throw new IllegalArgumentException(errorCodePrefix + "_OUTPUT_ROW_OBJECT_REQUIRED");
            }
            parsed.add(parseRowValues(row, businessColumns, nullableColumns, errorCodePrefix));
        }
        return List.copyOf(parsed);
    }

    private static Map<String, String> parseRowValues(
            JsonNode row,
            List<String> businessColumns,
            Set<String> nullableColumns,
            String errorCodePrefix
    ) {
        if (row.size() != businessColumns.size()) {
            throw new IllegalArgumentException(errorCodePrefix + "_OUTPUT_ROW_SCHEMA_INVALID");
        }
        Map<String, String> values = new LinkedHashMap<>();
        List<String> missing = new ArrayList<>();
        for (String column : businessColumns) {
            JsonNode value = row.get(column);
            if (value == null) {
                missing.add(column);
                continue;
            }
            boolean nullable = nullableColumns.contains(column);
            if (value.isNull()) {
                if (!nullable) {
                    missing.add(column);
                    continue;
                }
                values.put(column, null);
                continue;
            }
            if (!value.isTextual()) {
                missing.add(column);
                continue;
            }
            String text = value.textValue();
            if (text.isBlank()) {
                if (!nullable) {
                    missing.add(column);
                    continue;
                }
                values.put(column, null);
                continue;
            }
            values.put(column, text);
        }
        if (!missing.isEmpty()) {
            throw new IllegalArgumentException(errorCodePrefix + "_OUTPUT_ROW_FIELD_REQUIRED:" + String.join(",", missing));
        }
        return values;
    }
}
