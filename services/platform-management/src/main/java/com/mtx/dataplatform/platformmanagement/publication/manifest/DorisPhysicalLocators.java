package com.mtx.dataplatform.platformmanagement.publication.manifest;

import java.net.URI;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 解析 Worker Doris Writer 产生的受控物理定位符。
 * 支持的表名为固定白名单；调用方不能通过 locator 指定任意数据库或表。
 *
 * <p><b>白名单来源</b>：本类的默认白名单与「插件注册表实际能核验的表」由
 * {@code PhysicalOutputVerifierPluginRegistryTest} 断言一致。抽取前这里是手写清单，
 * 与 verifier 的 if/else 分支各自维护，新增表时漏改一处会静默失效。</p>
 */
public final class DorisPhysicalLocators {

    static final String DATABASE = "data_platform_poc";

    private static final String SCHEME = "doris";

    /** 允许的表名。与 {@link PhysicalOutputVerifierPluginRegistry#defaultAllowedTables()} 一致（由测试保证）。 */
    private static final Set<String> ALLOWED_TABLES = PhysicalOutputVerifierPluginRegistry.defaultAllowedTables();

    private static final Pattern SAFE_SEGMENT = Pattern.compile("[A-Za-z0-9_-][A-Za-z0-9._-]{0,127}");
    private static final Pattern POSITIVE_INTEGER = Pattern.compile("[1-9][0-9]{0,18}");

    private DorisPhysicalLocators() {
    }

    static boolean allowedForAttempt(
            String physicalLocator,
            String taskId,
            String attemptId,
            long fencingToken,
            Long claimGeneration
    ) {
        if (taskId == null || attemptId == null || fencingToken <= 0 || claimGeneration == null) {
            return false;
        }
        try {
            ParsedLocator locator = parse(physicalLocator);
            return taskId.equals(locator.taskId())
                    && attemptId.equals(locator.attemptId())
                    && fencingToken == locator.fencingToken()
                    && claimGeneration.equals(locator.claimGeneration());
        } catch (RuntimeException exception) {
            return false;
        }
    }

    static ParsedLocator parse(String physicalLocator) {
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
        if (segments.length != 5 || !ALLOWED_TABLES.contains(segments[0])) {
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
     * 外部无法据此构造任意表名的定位符，因为表名仍必须通过 {@link #parse(String)} 的白名单校验。</p>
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
