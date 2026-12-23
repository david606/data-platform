package com.mtx.dataplatform.contracts.ods;

import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * DWD 等下游层引用「一条 ODS 物理行」的稳定标识。
 *
 * <p><b>为什么需要它</b>：现有 Executor 的输入只能是 {@code ingestion-record/{uuid}/raw-payload}
 * （原始报文），没有任何读取 Doris 表的能力。DWD 需要「读 ODS 一行 → 写 DWD 一行」，
 * 因此引入本引用格式，作为 {@code inputRefs} 中 {@code ref} 的第二种 scheme。</p>
 *
 * <p><b>格式</b>：</p>
 * <pre>ods-row://{table}/{taskId}/{attemptId}/{fencingToken}/{claimGeneration}</pre>
 *
 * <p>该格式与 Doris 物理 Locator 的 5 段结构一致（表 + Claim 四元组），因此同一个 Claim
 * 身份既定位 ODS 行，也定位 DWD 行，追溯关系不依赖额外映射表。</p>
 *
 * <p><b>安全约束</b>：</p>
 * <ul>
 *   <li>表名必须在允许列表中（当前只允许 {@code ods_meituan_order}），不得由调用方任意指定；</li>
 *   <li>Claim 四元组必须符合各自的字符与数值约束，杜绝 SQL 注入；</li>
 *   <li>{@code version} 语义由调用方另行提供（这里是 ODS 行的内容摘要），不在本类校验。</li>
 * </ul>
 */
public final class OdsRowReference {

    /** ref 的 scheme 前缀。 */
    public static final String SCHEME = "ods-row://";

    /** 允许被下游读取的 ODS 表。新增表必须显式加入，防止任意表被 DWD 读取。 */
    private static final Pattern ALLOWED_TABLE = Pattern.compile("^(ods_meituan_order)$");

    private static final Pattern IDENTITY = Pattern.compile("[A-Za-z0-9_-][A-Za-z0-9._-]{0,127}");
    private static final Pattern POSITIVE_LONG = Pattern.compile("[1-9][0-9]{0,18}");

    private static final Pattern REF_PATTERN = Pattern.compile(
            "^ods-row://([a-z0-9_]{1,64})/([A-Za-z0-9._-]{1,128})/([A-Za-z0-9._-]{1,128})/([1-9][0-9]{0,18})/([1-9][0-9]{0,18})$");

    private final String table;
    private final String taskId;
    private final String attemptId;
    private final long fencingToken;
    private final long claimGeneration;

    private OdsRowReference(String table, String taskId, String attemptId,
                            long fencingToken, long claimGeneration) {
        this.table = table;
        this.taskId = taskId;
        this.attemptId = attemptId;
        this.fencingToken = fencingToken;
        this.claimGeneration = claimGeneration;
    }

    /** 判断一个 ref 是否为本类支持的格式。 */
    public static boolean matches(String ref) {
        return ref != null && REF_PATTERN.matcher(ref).matches();
    }

    /**
     * 解析并校验一个 ODS 行引用。
     *
     * @throws IllegalArgumentException 格式非法或表名不在允许列表
     */
    public static OdsRowReference parse(String ref) {
        if (ref == null || ref.isBlank()) {
            throw new IllegalArgumentException("ODS_ROW_REFERENCE_REQUIRED");
        }
        Matcher matcher = REF_PATTERN.matcher(ref.trim());
        if (!matcher.matches()) {
            throw new IllegalArgumentException("ODS_ROW_REFERENCE_UNSUPPORTED");
        }
        String table = matcher.group(1);
        if (!ALLOWED_TABLE.matcher(table).matches()) {
            throw new IllegalArgumentException("ODS_ROW_REFERENCE_TABLE_NOT_ALLOWED:" + table);
        }
        String taskId = matcher.group(2);
        String attemptId = matcher.group(3);
        if (!IDENTITY.matcher(taskId).matches() || !IDENTITY.matcher(attemptId).matches()) {
            throw new IllegalArgumentException("ODS_ROW_REFERENCE_IDENTITY_INVALID");
        }
        if (!POSITIVE_LONG.matcher(matcher.group(4)).matches()
                || !POSITIVE_LONG.matcher(matcher.group(5)).matches()) {
            throw new IllegalArgumentException("ODS_ROW_REFERENCE_CLAIM_NUMBER_INVALID");
        }
        return new OdsRowReference(table, taskId, attemptId,
                Long.parseLong(matcher.group(4)), Long.parseLong(matcher.group(5)));
    }

    /** 构造一个规范化 ref 字符串。 */
    public static String format(String table, String taskId, String attemptId,
                                long fencingToken, long claimGeneration) {
        return SCHEME + table + "/" + taskId + "/" + attemptId + "/"
                + fencingToken + "/" + claimGeneration;
    }

    public String table() {
        return table;
    }

    public String taskId() {
        return taskId;
    }

    public String attemptId() {
        return attemptId;
    }

    public long fencingToken() {
        return fencingToken;
    }

    public long claimGeneration() {
        return claimGeneration;
    }

    /** 该引用对应的物理 Locator（与 Doris 物理定位器同构）。 */
    public String physicalLocator() {
        return "doris://data_platform_poc/" + table + "/" + taskId + "/" + attemptId
                + "/" + fencingToken + "/" + claimGeneration;
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof OdsRowReference ref
                && table.equals(ref.table)
                && taskId.equals(ref.taskId)
                && attemptId.equals(ref.attemptId)
                && fencingToken == ref.fencingToken
                && claimGeneration == ref.claimGeneration;
    }

    @Override
    public int hashCode() {
        return Objects.hash(table, taskId, attemptId, fencingToken, claimGeneration);
    }

    @Override
    public String toString() {
        return format(table, taskId, attemptId, fencingToken, claimGeneration);
    }
}
