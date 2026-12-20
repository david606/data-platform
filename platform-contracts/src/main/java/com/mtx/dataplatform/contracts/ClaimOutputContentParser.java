package com.mtx.dataplatform.contracts;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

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
 * 若未来需要多行或可选字段，应新增独立解析入口，而不是放宽本类并影响已发布数据。</p>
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
        Objects.requireNonNull(mapper, "mapper");
        Objects.requireNonNull(outputType, "outputType");
        Objects.requireNonNull(businessColumns, "businessColumns");
        Objects.requireNonNull(errorCodePrefix, "errorCodePrefix");
        if (businessColumns.isEmpty()) {
            throw new IllegalArgumentException(errorCodePrefix + "_OUTPUT_COLUMNS_REQUIRED");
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
            if (value == null || !value.isTextual() || value.textValue().isBlank()) {
                missing.add(column);
                continue;
            }
            values.put(column, value.textValue());
        }
        if (!missing.isEmpty()) {
            throw new IllegalArgumentException(errorCodePrefix + "_OUTPUT_ROW_FIELD_REQUIRED:" + String.join(",", missing));
        }
        return values;
    }
}
