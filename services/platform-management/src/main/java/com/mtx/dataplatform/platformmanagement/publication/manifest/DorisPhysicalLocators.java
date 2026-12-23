package com.mtx.dataplatform.platformmanagement.publication.manifest;

import java.net.URI;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 解析 Worker Doris Writer 产生的受控物理定位符。
 * 支持的表名为固定白名单；调用方不能通过 locator 指定任意数据库或表。
 */
final class DorisPhysicalLocators {

    static final String DATABASE = "data_platform_poc";
    static final String LEGACY_TABLE = "poc_events";
    static final String ODS_ORDER_TABLE = "ods_order_poc";
    static final String ODS_PAYMENT_TABLE = "ods_payment_poc";
    static final String ODS_MEITUAN_ORDER_TABLE = "ods_meituan_order";
    /** 美团订单 DWD 表（E3-01）。 */
    static final String DWD_MEITUAN_ORDER_TABLE = "dwd_meituan_order";
    /** 美团订单状态维度表（E4-01）。 */
    static final String DIM_MEITUAN_ORDER_STATUS_TABLE = "dim_meituan_order_status";
    /** 美团订单按日状态汇总表（E5-01-03）。 */
    static final String DWS_MEITUAN_ORDER_STATUS_DAILY_TABLE = "dws_meituan_order_status_daily";

    private static final String SCHEME = "doris";
    private static final Set<String> ALLOWED_TABLES = Set.of(
            LEGACY_TABLE, ODS_ORDER_TABLE, ODS_PAYMENT_TABLE,
            ODS_MEITUAN_ORDER_TABLE, DWD_MEITUAN_ORDER_TABLE, DIM_MEITUAN_ORDER_STATUS_TABLE,
            DWS_MEITUAN_ORDER_STATUS_DAILY_TABLE);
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

    record ParsedLocator(
            String table,
            String taskId,
            String attemptId,
            long fencingToken,
            long claimGeneration
    ) {
    }
}
