package com.mtx.dataplatform.platformmanagement.publication.manifest;

import java.net.URI;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 解析 Worker Doris Writer 产生的受控物理定位符。
 * 支持的表名由调用方传入的白名单决定；调用方不能通过 locator 指定任意数据库或表。
 *
 * <p><b>白名单来源（本类不持有任何表名）</b>：允许的表名必须由调用方显式传入，
 * 生产路径统一取 {@link PhysicalOutputVerifierPluginRegistry#allowedLocatorTables()}——
 * 即「全部已注册插件的表名 ∪ 旧版回退表」。本类刻意不再维护静态白名单：
 * 只要白名单还存在第二处副本，新增表时就必然存在「漏改一处导致新表被
 * {@code PHYSICAL_LOCATOR_INVALID} 拒绝」的失效模式。</p>
 *
 * <p><b>为什么把白名单做成参数而不是字段</b>：本类是无状态工具类，解析结果只取决于
 * 「locator 文本 + 本次调用给定的白名单」。把白名单显式化可以让调用点一眼看出
 * 「这一次解析依据的是哪份表集合」，也避免为测试引入静态可变状态。</p>
 */
public final class DorisPhysicalLocators {

    static final String DATABASE = "data_platform_poc";

    private static final String SCHEME = "doris";

    private static final Pattern SAFE_SEGMENT = Pattern.compile("[A-Za-z0-9_-][A-Za-z0-9._-]{0,127}");
    private static final Pattern POSITIVE_INTEGER = Pattern.compile("[1-9][0-9]{0,18}");

    private DorisPhysicalLocators() {
    }

    /**
     * 判断定位符是否受控且属于指定 Attempt。
     *
     * @param allowedTables 允许的表名集合，生产路径应为
     *                      {@link PhysicalOutputVerifierPluginRegistry#allowedLocatorTables()}
     */
    static boolean allowedForAttempt(
            String physicalLocator,
            Set<String> allowedTables,
            String taskId,
            String attemptId,
            long fencingToken,
            Long claimGeneration
    ) {
        if (taskId == null || attemptId == null || fencingToken <= 0 || claimGeneration == null) {
            return false;
        }
        try {
            ParsedLocator locator = parse(physicalLocator, allowedTables);
            return taskId.equals(locator.taskId())
                    && attemptId.equals(locator.attemptId())
                    && fencingToken == locator.fencingToken()
                    && claimGeneration.equals(locator.claimGeneration());
        } catch (RuntimeException exception) {
            return false;
        }
    }

    /**
     * 解析一个 Doris 物理定位符。
     *
     * @param allowedTables 允许的表名集合；{@code null} 视为空集合（全部拒绝），
     *                      不会退化为「放行任意表名」
     * @throws IllegalArgumentException 格式非法、表名不在白名单或 Claim 身份非法
     */
    static ParsedLocator parse(String physicalLocator, Set<String> allowedTables) {
        if (physicalLocator == null || physicalLocator.isBlank()) {
            throw new IllegalArgumentException("Physical locator must not be blank");
        }
        URI uri = URI.create(physicalLocator);
        if (!SCHEME.equals(uri.getScheme())
                || uri.getRawUserInfo() != null
                || uri.getPort() != -1
                || uri.getRawQuery() != null
                || uri.getRawFragment() != null
                || !DATABASE.equals(uri.getRawAuthority())) {
            throw new IllegalArgumentException("Doris physical locator authority is not allowed");
        }
        String rawPath = uri.getRawPath();
        if (rawPath == null || !rawPath.startsWith("/") || rawPath.endsWith("/") || rawPath.contains("%")) {
            throw new IllegalArgumentException("Doris physical locator path is not canonical");
        }
        String[] segments = rawPath.substring(1).split("/", -1);
        // 白名单为空时一律拒绝：缺失白名单不得解释为「无限制」。
        if (segments.length != 5 || allowedTables == null || !allowedTables.contains(segments[0])) {
            throw new IllegalArgumentException("Doris physical locator table or path is not allowed");
        }
        String taskId = requireSegment(segments[1]);
        String attemptId = requireSegment(segments[2]);
        long fencingToken = positiveLong(segments[3], "fencingToken");
        long claimGeneration = positiveLong(segments[4], "claimGeneration");
        return new ParsedLocator(segments[0], taskId, attemptId, fencingToken, claimGeneration);
    }

    private static String requireSegment(String segment) {
        if (!SAFE_SEGMENT.matcher(segment).matches()) {
            throw new IllegalArgumentException("Doris physical locator contains an unsafe segment");
        }
        return segment;
    }

    private static long positiveLong(String segment, String name) {
        if (!POSITIVE_INTEGER.matcher(segment).matches()) {
            throw new IllegalArgumentException(name + " must be a positive integer");
        }
        try {
            return Long.parseLong(segment);
        } catch (NumberFormatException exception) {
            throw new IllegalArgumentException(name + " is out of range", exception);
        }
    }

    /**
     * 已解析的 Doris 物理定位符。
     *
     * <p>公开是为了让业务包内的按表核验插件可以接收它（I-2 抽取后插件位于
     * {@code manifest.meituan} 子包）。它只承载已通过格式与归属校验的只读字段；
     * 外部无法据此构造任意表名的定位符，因为表名仍必须通过
     * {@link #parse(String, Set)} 的白名单校验。</p>
     */
    public record ParsedLocator(
            String table,
            String taskId,
            String attemptId,
            long fencingToken,
            long claimGeneration
    ) {
    }
}
