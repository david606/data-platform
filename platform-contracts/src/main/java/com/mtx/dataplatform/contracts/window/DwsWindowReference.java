package com.mtx.dataplatform.contracts.window;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.HexFormat;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 引用「一个统计窗口」的稳定标识，作为 {@code inputRefs} 的第三种 scheme。
 *
 * <p><b>为什么需要它</b>：DWS 必须读<b>多条</b> DWD 行，而现有两个输入通道都只能给一条：
 * {@code ingestion-record/.../raw-payload} 是单条原始报文，{@code ods-row://} 是
 * 「按 Claim 四元组读恰好一行」。同时 {@code inputRefs} 不得为空
 * （{@code TaskExecutionService.validateReferences(..., required=true)}），
 * 因此「只用 {@code resourceRefs} 传 statDate」的方案会让 Executor 永远不可达。</p>
 *
 * <p><b>格式</b>：</p>
 * <pre>dws-window://{statDate}</pre>
 *
 * <p><b>刻意不含的内容（每条都是为了不把业务逻辑塞进平台通用解析器）</b>：</p>
 * <ul>
 *   <li><b>无表名段</b>：因此不引入新的表名注入面（对比 {@code ods-row://{table}/...} 需要白名单）；</li>
 *   <li><b>无规则版本</b>：{@code aggregate_rule_version} 由 Executor 常量提供，不进入 ref；</li>
 *   <li><b>无业务标识</b>：不认识「美团」「订单」「DWS」，只认识 {@code windowType=STAT_DATE}。</li>
 * </ul>
 * <p>因此本类可以安全地位于 {@code platform-contracts}，与 {@code OdsRowReference} 同位置同风格。</p>
 *
 * <p><b>{@code version} 语义</b>：窗口描述的<b>内容摘要</b> =
 * {@code sha256(规范化窗口 JSON 字节)}，小写十六进制。解析器读取后重新计算并比对，
 * 不一致即失败 —— 与 {@code OdsRowInputResolver} 的「摘要不匹配就拒绝」完全同一纪律。
 * 规范化 JSON 只有恰好两个字段且顺序固定，用字符串拼接构造（不依赖 {@code ObjectMapper}
 * 的字段顺序），保证跨 JVM 可复现。</p>
 */
public final class DwsWindowReference {

    /** ref 的 scheme 前缀。 */
    public static final String SCHEME = "dws-window://";

    /** 唯一支持的窗口类型。新增窗口类型必须显式扩展，不做模糊匹配。 */
    public static final String WINDOW_TYPE_STAT_DATE = "STAT_DATE";

    private static final Pattern REF_PATTERN =
            Pattern.compile("^dws-window://(\\d{4}-\\d{2}-\\d{2})$");

    private final String statDate;

    private DwsWindowReference(String statDate) {
        this.statDate = statDate;
    }

    /** 判断一个 ref 是否为本类支持的格式。 */
    public static boolean matches(String ref) {
        return ref != null && REF_PATTERN.matcher(ref).matches();
    }

    /**
     * 解析并校验一个统计窗口引用。
     *
     * @throws IllegalArgumentException 格式非法或日期不是合法日历日
     */
    public static DwsWindowReference parse(String ref) {
        if (ref == null || ref.isBlank()) {
            throw new IllegalArgumentException("DWS_WINDOW_REFERENCE_REQUIRED");
        }
        Matcher matcher = REF_PATTERN.matcher(ref.trim());
        if (!matcher.matches()) {
            // 覆盖：非零填充日期、多余路径段、非法字符、缺失 scheme。
            throw new IllegalArgumentException("DWS_WINDOW_REFERENCE_UNSUPPORTED");
        }
        String statDate = matcher.group(1);
        try {
            // 严格日历校验：2026-02-30 格式合法但不存在，必须拒绝。
            LocalDate.parse(statDate);
        } catch (DateTimeParseException exception) {
            throw new IllegalArgumentException("DWS_WINDOW_REFERENCE_DATE_INVALID", exception);
        }
        return new DwsWindowReference(statDate);
    }

    /** 构造一个规范化 ref 字符串。 */
    public static String format(String statDate) {
        return SCHEME + statDate;
    }

    /**
     * 规范化窗口 JSON：字段顺序固定，恰好 2 个字段。
     *
     * <p>用字符串拼接而不是 {@code ObjectMapper}：字段顺序必须与 JVM、Jackson 版本、
     * 宿主配置无关，否则摘要会在不同环境下漂移，导致已固定的 {@code inputRef.version} 失效。</p>
     */
    public static String canonicalWindowJson(String statDate) {
        return "{\"windowType\":\"" + WINDOW_TYPE_STAT_DATE + "\",\"statDate\":\"" + statDate + "\"}";
    }

    /** 窗口描述的内容摘要：规范化 JSON 的 SHA-256，小写十六进制。 */
    public static String version(String statDate) {
        // 先校验日期，避免为非法日期产出可用的 version。
        parse(format(statDate));
        return sha256Hex(canonicalWindowJson(statDate).getBytes(StandardCharsets.UTF_8));
    }

    public String statDate() {
        return statDate;
    }

    public String ref() {
        return format(statDate);
    }

    /** 该引用的 {@code inputRefs[].version}。 */
    public String version() {
        return version(statDate);
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof DwsWindowReference reference && statDate.equals(reference.statDate);
    }

    @Override
    public int hashCode() {
        return Objects.hash(statDate);
    }

    @Override
    public String toString() {
        return ref();
    }

    private static String sha256Hex(byte[] content) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }
}
