package com.mtx.dataplatform.contracts;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 一种「按 Claim 身份隔离」的物理输出行类型声明。
 *
 * <p>用途：把「输出类型 → 物理表 / 逻辑对象 / Storage Profile / 列结构 / Schema Digest」这一组
 * 事实集中声明一次，供 Worker 写入端、Platform Management 验证端和 Data Service 读取端共同引用。
 * 新增业务输出类型时只新增一个声明与对应实现，不需要修改平台内部的分派代码。</p>
 *
 * <p>关键约束（易误解行为）：</p>
 * <ol>
 *   <li>{@link #schemaDescriptor()} 是 Schema Digest 的唯一输入口径，必须与既有已发布摘要保持一致；
 *       修改它会改变 Digest，进而使已 pin 旧 Digest 的 dataset_version 无法读取。</li>
 *   <li>{@link #columns()} 的顺序同时决定规范化字节的字段顺序。调整顺序会改变 Content Digest。</li>
 *   <li>构造时校验每一列的 {@code 列名|类型|空值标记|键标记} 都能在描述符中找到，
 *       避免「列定义」与「摘要口径」两份事实悄悄漂移。</li>
 * </ol>
 */
public record ClaimOutputSchema(
        String outputType,
        String table,
        String logicalObjectId,
        String storageProfileId,
        String schemaDescriptor,
        List<Column> columns
) {

    /** 输出类型标识，例如 {@code ODS_ORDER_POC_V1}；写入正文的 {@code output_type} 必须精确等于它。 */
    private static final Pattern OUTPUT_TYPE = Pattern.compile("[A-Z][A-Z0-9_]{0,63}");
    /** 物理表名；只允许受控标识符，禁止调用方通过配置注入任意 SQL 片段。 */
    private static final Pattern TABLE = Pattern.compile("[A-Za-z0-9_][A-Za-z0-9_]{0,63}");
    private static final Pattern PROFILE_ID = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._:-]{0,127}");
    private static final Pattern COLUMN_NAME = Pattern.compile("[A-Za-z0-9_][A-Za-z0-9_]{0,63}");
    /** 从 Doris 类型声明中解析最大字符长度，例如 {@code VARCHAR(128)} 或 {@code CHAR(64)}。 */
    private static final Pattern CHARACTER_LENGTH = Pattern.compile("(?:VAR)?CHAR\\((\\d{1,9})\\)");

    public ClaimOutputSchema {
        requireMatch(outputType, OUTPUT_TYPE, "outputType");
        requireMatch(table, TABLE, "table");
        requireText(logicalObjectId, "logicalObjectId");
        requireMatch(storageProfileId, PROFILE_ID, "storageProfileId");
        requireText(schemaDescriptor, "schemaDescriptor");
        Objects.requireNonNull(columns, "columns");
        columns = List.copyOf(columns);
        if (columns.isEmpty()) {
            throw new IllegalArgumentException("claim output schema must declare at least one column");
        }

        Set<String> names = new HashSet<>();
        Set<String> descriptorLines = new HashSet<>(List.of(schemaDescriptor.split("\n", -1)));
        for (Column column : columns) {
            Objects.requireNonNull(column, "column");
            if (!names.add(column.name())) {
                throw new IllegalArgumentException("duplicate claim output column: " + column.name());
            }
            String expected = column.name() + "|" + column.dorisType() + "|"
                    + (column.nullable() ? "NULL" : "NOT_NULL") + "|"
                    + (column.key() ? "KEY" : "VALUE");
            if (!descriptorLines.contains(expected)) {
                throw new IllegalArgumentException(
                        "schemaDescriptor does not describe column " + column.name() + " as " + expected);
            }
        }
    }

    /** 列名列表，顺序即规范化字节的字段顺序。 */
    public List<String> columnNames() {
        return columns.stream().map(Column::name).toList();
    }

    /** Schema Digest：描述符 UTF-8 字节的 SHA-256，小写十六进制。 */
    public String schemaDigest() {
        return sha256Hex(schemaDescriptor.getBytes(StandardCharsets.UTF_8));
    }

    /** 该列允许的最大字符长度；非字符类型返回 {@link Integer#MAX_VALUE}。 */
    public int maxCharacterLength(String columnName) {
        Column column = requireColumn(columnName);
        Matcher matcher = CHARACTER_LENGTH.matcher(column.dorisType());
        if (!matcher.matches()) {
            return Integer.MAX_VALUE;
        }
        return Integer.parseInt(matcher.group(1));
    }

    public Column requireColumn(String columnName) {
        return columns.stream()
                .filter(column -> column.name().equals(columnName))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("unknown claim output column: " + columnName));
    }

    /**
     * 单列声明。
     *
     * @param name      物理列名
     * @param dorisType Doris 类型声明，必须与物理表 {@code DESC} 结果一致
     * @param key       是否属于 Doris UNIQUE KEY（Claim 四元组为 KEY，业务列为 VALUE）
     * @param nullable  是否允许空值
     */
    public record Column(String name, String dorisType, boolean key, boolean nullable) {
        public Column {
            requireMatch(name, COLUMN_NAME, "column name");
            requireText(dorisType, "dorisType");
        }
    }

    private static void requireText(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
    }

    private static void requireMatch(String value, Pattern pattern, String name) {
        requireText(value, name);
        if (!pattern.matcher(value).matches()) {
            throw new IllegalArgumentException(name + " has an unsupported format: " + value);
        }
    }

    static String sha256Hex(byte[] content) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }

    /** 仅用于错误信息本地化，避免依赖平台默认 Locale。 */
    static String upper(String value) {
        return value.toUpperCase(Locale.ROOT);
    }
}
