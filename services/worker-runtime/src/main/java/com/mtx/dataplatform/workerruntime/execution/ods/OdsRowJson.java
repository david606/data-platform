package com.mtx.dataplatform.workerruntime.execution.ods;

/**
 * ODS 行手写 JSON 片段。抽出来只是为了两张表共用同一套转义与 NULL 规则，不改变字节。
 */
final class OdsRowJson {

    private OdsRowJson() {
    }

    static void appendString(StringBuilder json, String name, String value) {
        json.append('"').append(name).append("\":");
        if (value == null) {
            json.append("null");
        } else {
            escape(json, value);
        }
        json.append(',');
    }

    static void appendNullableString(StringBuilder json, String name, String value) {
        appendString(json, name, value);
    }

    static void appendNullableLong(StringBuilder json, String name, Long value) {
        json.append('"').append(name).append("\":");
        // NULL 必须写成 JSON null：写成 0 会把「来源未提供」伪装成「来源给了 0」。
        json.append(value == null ? "null" : value.toString()).append(',');
    }

    static void appendNumber(StringBuilder json, String name, int value) {
        json.append('"').append(name).append("\":").append(value).append(',');
    }

    static void appendNumber(StringBuilder json, String name, long value) {
        json.append('"').append(name).append("\":").append(value).append(',');
    }

    static void escape(StringBuilder json, String value) {
        appendQuoted(json, value);
    }

    /** 追加一个带引号的 JSON 字符串值（不含字段名）。 */
    static void appendQuoted(StringBuilder json, String value) {
        json.append('"');
        for (int i = 0; i < value.length(); i++) {
            char ch = value.charAt(i);
            switch (ch) {
                case '"' -> json.append("\\\"");
                case '\\' -> json.append("\\\\");
                case '\n' -> json.append("\\n");
                case '\r' -> json.append("\\r");
                case '\t' -> json.append("\\t");
                default -> {
                    if (ch < 0x20) {
                        json.append(String.format("\\u%04x", (int) ch));
                    } else {
                        json.append(ch);
                    }
                }
            }
        }
        json.append('"');
    }
}
