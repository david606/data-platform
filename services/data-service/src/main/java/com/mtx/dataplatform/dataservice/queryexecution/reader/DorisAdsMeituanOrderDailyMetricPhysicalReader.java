package com.mtx.dataplatform.dataservice.queryexecution.reader;

import com.mtx.dataplatform.contracts.example.AdsMeituanOrderDailyMetricRow;
import com.mtx.dataplatform.dataservice.doris.DorisProperties;
import com.mtx.dataplatform.dataservice.queryexecution.QueryCancellationContext;
import com.mtx.dataplatform.dataservice.queryexecution.QueryCancellationReason;
import com.mtx.dataplatform.dataservice.queryexecution.QueryExecutionDeadline;
import com.mtx.dataplatform.dataservice.queryexecution.QueryExecutionService;
import com.mtx.dataplatform.dataservice.queryexecution.QueryPlanner;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import javax.sql.DataSource;
import java.net.URI;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.SQLTimeoutException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * 读取 Worker Runtime 写入的美团订单日订单量 ADS 指标物理行（{@code ads_meituan_order_daily_metric}）。
 *
 * <p>与 {@link DorisDwsMeituanOrderStatusDailyPhysicalReader} 结构对称：Locator 只携带固定表上的
 * Claim 四元组；数据库、表、列和连接均由本 Reader 固定或由受控 DataSource 提供。
 * Manifest 的 Schema、摘要、字节数和行数证据必须与物理行一致，
 * 之后复用统一逻辑 Reader 的过滤、排序和分页语义。</p>
 *
 * <p><b>查询边界（关键）</b>：本 Reader 只按计划里的 Manifest 成员逐个精确读取，
 * <b>绝不</b>按 {@code stat_date} 扫描整张物理表。因此「查询结果只返回已发布 Manifest 对应的
 * ADS 成员」不是本类的策略选择，而是结构约束：没有出现在计划成员里的行无法被读到。</p>
 *
 * <p><b>本表零可空列</b>，因此计数列全部以 {@code long} 读回，不存在「NULL 被读成 0」的风险。</p>
 *
 * <p>隔离性：本 Reader 只声明自己的 Storage Profile
 * {@code doris-example-ads-meituan-order-daily-metric-v1}，
 * 不读取、不修改 ODS / DWD / DIM / DWS 数据集或 POC 数据集的任何数据或注册状态。</p>
 */
@Component
@ConditionalOnProperty(prefix = "platform.doris", name = "enabled", havingValue = "true")
public final class DorisAdsMeituanOrderDailyMetricPhysicalReader implements RoutedPhysicalReader {

    static final String SELECT_SQL = """
            SELECT task_id, attempt_id, fencing_token, claim_generation,
                   stat_date, metric_rule_version,
                   order_count_total, order_count_business_usable, order_count_not_business_usable,
                   source_dws_row_count, source_dataset_id, source_aggregate_rule_version,
                   source_dws_evidence_digest
            FROM data_platform_poc.ads_meituan_order_daily_metric
            WHERE task_id = ?
              AND attempt_id = ?
              AND fencing_token = ?
              AND claim_generation = ?
            LIMIT 2
            """;
    static final String DESCRIBE_SQL = "DESC data_platform_poc.ads_meituan_order_daily_metric";
    static final String STORAGE_PROFILE_ID = AdsMeituanOrderDailyMetricRow.STORAGE_PROFILE_ID;

    private static final String DATABASE = "data_platform_poc";
    private static final String TABLE = AdsMeituanOrderDailyMetricRow.TABLE;
    private static final Pattern SAFE_SEGMENT = Pattern.compile("[A-Za-z0-9_-][A-Za-z0-9._-]{0,127}");
    private static final Pattern POSITIVE_INTEGER = Pattern.compile("[1-9][0-9]{0,18}");
    private static final long MIN_STATEMENT_BUDGET_MILLIS = 1_000L;

    private static final List<ColumnSchema> EXPECTED_SCHEMA = List.of(
            new ColumnSchema("task_id", "VARCHAR(128)", false, true),
            new ColumnSchema("attempt_id", "VARCHAR(128)", false, true),
            new ColumnSchema("fencing_token", "BIGINT", false, true),
            new ColumnSchema("claim_generation", "BIGINT", false, true),
            new ColumnSchema("stat_date", "VARCHAR(10)", false, false),
            new ColumnSchema("metric_rule_version", "VARCHAR(64)", false, false),
            new ColumnSchema("order_count_total", "BIGINT", false, false),
            new ColumnSchema("order_count_business_usable", "BIGINT", false, false),
            new ColumnSchema("order_count_not_business_usable", "BIGINT", false, false),
            new ColumnSchema("source_dws_row_count", "BIGINT", false, false),
            new ColumnSchema("source_dataset_id", "VARCHAR(128)", false, false),
            new ColumnSchema("source_aggregate_rule_version", "VARCHAR(64)", false, false),
            new ColumnSchema("source_dws_evidence_digest", "CHAR(64)", false, false)
    );

    private final DataSource dataSource;
    private final Duration connectionTimeout;

    @Autowired
    public DorisAdsMeituanOrderDailyMetricPhysicalReader(
            @Qualifier("dorisDataSource") DataSource dataSource,
            DorisProperties properties
    ) {
        this(dataSource, properties.getDatasource().getConnectionTimeout());
    }

    DorisAdsMeituanOrderDailyMetricPhysicalReader(DataSource dataSource, Duration connectionTimeout) {
        this.dataSource = Objects.requireNonNull(dataSource, "dataSource");
        this.connectionTimeout = Objects.requireNonNull(connectionTimeout, "connectionTimeout");
    }

    @Override
    public String storageEngine() {
        return "DORIS";
    }

    @Override
    public String storageProfileId() {
        return STORAGE_PROFILE_ID;
    }

    @Override
    public PhysicalReadResult read(
            QueryPlanner.LogicalQueryPlan plan,
            QueryExecutionDeadline deadline,
            QueryCancellationContext cancellationContext
    ) {
        Objects.requireNonNull(plan, "plan");
        Objects.requireNonNull(deadline, "deadline");
        Objects.requireNonNull(cancellationContext, "cancellationContext");
        ensureActive(deadline, cancellationContext);

        Map<String, List<Map<String, Object>>> rowsByLocator = new LinkedHashMap<>();
        for (QueryPlanner.PhysicalMember member : plan.members()) {
            ensureActive(deadline, cancellationContext);
            ParsedLocator locator = parseAndValidate(member);
            AdsMeituanOrderDailyMetricRow row = readOne(member, locator, deadline, cancellationContext);
            if (rowsByLocator.putIfAbsent(member.physicalLocator(), List.of(toPhysicalRow(row))) != null) {
                throw violation("DORIS_ADS_MEITUAN_ORDER_DAILY_METRIC_DUPLICATE_PHYSICAL_LOCATOR");
            }
        }

        ensureActive(deadline, cancellationContext);
        // 复用统一过滤、排序、分页与结果上限规则，避免形成第二套查询语义。
        return new MockPhysicalReader(rowsByLocator).read(plan, deadline, cancellationContext);
    }

    private AdsMeituanOrderDailyMetricRow readOne(
            QueryPlanner.PhysicalMember member,
            ParsedLocator locator,
            QueryExecutionDeadline deadline,
            QueryCancellationContext cancellationContext
    ) {
        verifyManifestSchema(member);
        long minimumBudgetMillis = connectionTimeout.toMillis() + MIN_STATEMENT_BUDGET_MILLIS;
        if (deadline.remainingMillis() <= minimumBudgetMillis) {
            timeout(cancellationContext);
        }

        try (Connection connection = dataSource.getConnection()) {
            ensureActive(deadline, cancellationContext);
            List<ColumnSchema> actualSchema = describe(connection, deadline, cancellationContext);
            if (!EXPECTED_SCHEMA.equals(actualSchema)) {
                throw violation("DORIS_ADS_MEITUAN_ORDER_DAILY_METRIC_SCHEMA_MISMATCH");
            }

            try (PreparedStatement statement = connection.prepareStatement(SELECT_SQL)) {
                statement.setQueryTimeout(statementTimeoutSeconds(deadline, cancellationContext));
                statement.setMaxRows(2);
                statement.setString(1, locator.taskId());
                statement.setString(2, locator.attemptId());
                statement.setLong(3, locator.fencingToken());
                statement.setLong(4, locator.claimGeneration());

                try (ResultSet resultSet = statement.executeQuery()) {
                    ensureActive(deadline, cancellationContext);
                    if (!resultSet.next()) {
                        throw violation("DORIS_ADS_MEITUAN_ORDER_DAILY_METRIC_NOT_FOUND");
                    }
                    AdsMeituanOrderDailyMetricRow row = mapRow(resultSet);
                    if (resultSet.next()) {
                        throw violation("DORIS_ADS_MEITUAN_ORDER_DAILY_METRIC_RESULT_AMBIGUOUS");
                    }
                    ensureActive(deadline, cancellationContext);
                    verifyManifestContent(member, row);
                    return row;
                }
            }
        } catch (SQLTimeoutException exception) {
            timeout(cancellationContext, exception);
            throw new IllegalStateException("unreachable");
        } catch (SQLException exception) {
            if (deadline.isExpired()) {
                timeout(cancellationContext, exception);
            }
            throw new IllegalStateException(
                    "DORIS_ADS_MEITUAN_ORDER_DAILY_METRIC_QUERY_FAILED", exception);
        } catch (IllegalArgumentException exception) {
            throw violation("DORIS_ADS_MEITUAN_ORDER_DAILY_METRIC_ROW_INVALID");
        }
    }

    private static List<ColumnSchema> describe(
            Connection connection,
            QueryExecutionDeadline deadline,
            QueryCancellationContext cancellationContext
    ) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(DESCRIBE_SQL)) {
            statement.setQueryTimeout(statementTimeoutSeconds(deadline, cancellationContext));
            try (ResultSet resultSet = statement.executeQuery()) {
                List<ColumnSchema> schema = new ArrayList<>();
                while (resultSet.next()) {
                    ensureActive(deadline, cancellationContext);
                    schema.add(new ColumnSchema(
                            resultSet.getString("Field"),
                            normalizeType(resultSet.getString("Type")),
                            normalizeBoolean(resultSet.getString("Null")),
                            normalizeBoolean(resultSet.getString("Key"))));
                }
                return List.copyOf(schema);
            }
        }
    }

    private static AdsMeituanOrderDailyMetricRow mapRow(ResultSet resultSet) throws SQLException {
        return new AdsMeituanOrderDailyMetricRow(
                resultSet.getString("task_id"),
                resultSet.getString("attempt_id"),
                resultSet.getLong("fencing_token"),
                resultSet.getLong("claim_generation"),
                resultSet.getString("stat_date"),
                resultSet.getString("metric_rule_version"),
                resultSet.getLong("order_count_total"),
                resultSet.getLong("order_count_business_usable"),
                resultSet.getLong("order_count_not_business_usable"),
                resultSet.getLong("source_dws_row_count"),
                resultSet.getString("source_dataset_id"),
                resultSet.getString("source_aggregate_rule_version"),
                resultSet.getString("source_dws_evidence_digest"));
    }

    /**
     * 构造投影行。
     *
     * <p>计数列以 {@code Long} 输出，与契约的 {@code LogicalType.LONG} 一致；
     * 本表零可空列，因此不存在 {@code Map.copyOf} 遇到 {@code null} 的问题。</p>
     */
    private static Map<String, Object> toPhysicalRow(AdsMeituanOrderDailyMetricRow row) {
        Map<String, Object> values = new LinkedHashMap<>();
        values.put("stat_date", row.statDate());
        values.put("metric_rule_version", row.metricRuleVersion());
        values.put("order_count_total", row.orderCountTotal());
        values.put("order_count_business_usable", row.orderCountBusinessUsable());
        values.put("order_count_not_business_usable", row.orderCountNotBusinessUsable());
        values.put("source_dws_row_count", row.sourceDwsRowCount());
        values.put("source_dataset_id", row.sourceDatasetId());
        values.put("source_aggregate_rule_version", row.sourceAggregateRuleVersion());
        values.put("source_dws_evidence_digest", row.sourceDwsEvidenceDigest());
        return Collections.unmodifiableMap(new LinkedHashMap<>(values));
    }

    private static void verifyManifestSchema(QueryPlanner.PhysicalMember member) {
        if (!AdsMeituanOrderDailyMetricRow.schemaDigest().equalsIgnoreCase(member.schemaDigest())) {
            throw violation("DORIS_ADS_MEITUAN_ORDER_DAILY_METRIC_SCHEMA_DIGEST_MISMATCH");
        }
    }

    private static void verifyManifestContent(
            QueryPlanner.PhysicalMember member, AdsMeituanOrderDailyMetricRow row) {
        String digest = row.contentDigest();
        String objectVersion = "sha256:" + digest;
        long byteSize = row.canonicalBytes().length;
        if (member.physicalObjectVersion() == null || !objectVersion.equals(member.physicalObjectVersion())) {
            throw violation("DORIS_ADS_MEITUAN_ORDER_DAILY_METRIC_PHYSICAL_OBJECT_VERSION_MISMATCH");
        }
        if (member.contentDigest() == null || !digest.equalsIgnoreCase(member.contentDigest())) {
            throw violation("DORIS_ADS_MEITUAN_ORDER_DAILY_METRIC_CONTENT_DIGEST_MISMATCH");
        }
        if (member.rowCount() == null || member.rowCount() != 1L) {
            throw violation("DORIS_ADS_MEITUAN_ORDER_DAILY_METRIC_ROW_COUNT_MISMATCH");
        }
        if (member.byteSize() == null || member.byteSize() != byteSize) {
            throw violation("DORIS_ADS_MEITUAN_ORDER_DAILY_METRIC_BYTE_SIZE_MISMATCH");
        }
    }

    private static ParsedLocator parseAndValidate(QueryPlanner.PhysicalMember member) {
        if (!"OBJECT".equals(member.objectKind())
                || !"DORIS".equals(member.storageEngine())
                || !STORAGE_PROFILE_ID.equals(member.storageProfileId())) {
            throw violation("DORIS_ADS_MEITUAN_ORDER_DAILY_METRIC_STORAGE_PROFILE_MISMATCH");
        }
        try {
            URI uri = URI.create(member.physicalLocator());
            if (!"doris".equals(uri.getScheme())
                    || !DATABASE.equals(uri.getRawAuthority())
                    || uri.getRawUserInfo() != null
                    || uri.getPort() != -1
                    || uri.getRawQuery() != null
                    || uri.getRawFragment() != null) {
                throw new IllegalArgumentException("Doris locator authority is not allowed");
            }
            String path = uri.getRawPath();
            if (path == null || !path.startsWith("/") || path.endsWith("/") || path.contains("%")) {
                throw new IllegalArgumentException("Doris locator path is not canonical");
            }
            String[] segments = path.substring(1).split("/", -1);
            if (segments.length != 5 || !TABLE.equals(segments[0])) {
                throw new IllegalArgumentException(
                        "Doris locator must identify one ADS Meituan order daily metric row");
            }
            return new ParsedLocator(
                    safeSegment(segments[1]),
                    safeSegment(segments[2]),
                    positiveLong(segments[3]),
                    positiveLong(segments[4]));
        } catch (RuntimeException exception) {
            throw violation("DORIS_ADS_MEITUAN_ORDER_DAILY_METRIC_PHYSICAL_LOCATOR_INVALID");
        }
    }

    private static String safeSegment(String value) {
        if (value == null || !SAFE_SEGMENT.matcher(value).matches()) {
            throw new IllegalArgumentException("Unsafe locator segment");
        }
        return value;
    }

    private static long positiveLong(String value) {
        if (value == null || !POSITIVE_INTEGER.matcher(value).matches()) {
            throw new IllegalArgumentException("Claim identity must be positive");
        }
        return Long.parseLong(value);
    }

    private static String normalizeType(String value) {
        return value == null ? "" : value.replaceAll("\\s+", "").toUpperCase(Locale.ROOT);
    }

    private static boolean normalizeBoolean(String value) {
        return value != null && ("true".equalsIgnoreCase(value)
                || "yes".equalsIgnoreCase(value) || "1".equals(value));
    }

    private static int statementTimeoutSeconds(
            QueryExecutionDeadline deadline,
            QueryCancellationContext cancellationContext
    ) {
        long seconds = deadline.remainingNanos() / 1_000_000_000L;
        if (seconds < 1) {
            timeout(cancellationContext);
        }
        return Math.toIntExact(seconds);
    }

    private static void ensureActive(
            QueryExecutionDeadline deadline,
            QueryCancellationContext cancellationContext
    ) {
        if (cancellationContext.isCancellationRequested()) {
            throw new QueryExecutionService.QueryExecutionCancelledException(cancellationContext.reason());
        }
        if (deadline.isExpired()) {
            timeout(cancellationContext);
        }
    }

    private static void timeout(QueryCancellationContext cancellationContext) {
        cancellationContext.cancel(QueryCancellationReason.EXECUTION_TIMEOUT);
        throw new QueryExecutionService.QueryExecutionTimeoutException();
    }

    private static void timeout(QueryCancellationContext cancellationContext, Throwable cause) {
        cancellationContext.cancel(QueryCancellationReason.EXECUTION_TIMEOUT);
        throw new QueryExecutionService.QueryExecutionTimeoutException(cause);
    }

    private static QueryExecutionService.ReaderContractViolationException violation(String code) {
        return new QueryExecutionService.ReaderContractViolationException(code);
    }

    private record ColumnSchema(String name, String type, boolean nullable, boolean key) { }

    private record ParsedLocator(String taskId, String attemptId, long fencingToken, long claimGeneration) { }
}
