package com.mtx.dataplatform.dataservice.queryexecution.reader;

import com.mtx.dataplatform.contracts.example.OdsMeituanMealRow;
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
 * 读取 Worker Runtime 写入的美团出餐 ODS 物理行（{@code ods_meituan_meal}）。
 *
 * <p>855 / 969 类型专属可空列用 {@code getString} 读回，NULL 保持为 {@code null}。
 * 构造投影行不用 {@code Map.copyOf}。</p>
 */
@Component
@ConditionalOnProperty(prefix = "platform.doris", name = "enabled", havingValue = "true")
public final class DorisMeituanMealPhysicalReader implements RoutedPhysicalReader {

    static final String SELECT_SQL = """
            SELECT task_id, attempt_id, fencing_token, claim_generation,
                   callback_type, order_id, source_app_id, poi_code,
                   food_done_status, on_time_status, not_on_time_reason_type, meal_updated_at,
                   raw_source, wm_order_id_view, source_event_at,
                   input_ref, input_version, input_content_type, raw_payload_sha256
            FROM data_platform_poc.ods_meituan_meal
            WHERE task_id = ?
              AND attempt_id = ?
              AND fencing_token = ?
              AND claim_generation = ?
            LIMIT 2
            """;
    static final String DESCRIBE_SQL = "DESC data_platform_poc.ods_meituan_meal";
    static final String STORAGE_PROFILE_ID = OdsMeituanMealRow.STORAGE_PROFILE_ID;

    private static final String DATABASE = "data_platform_poc";
    private static final String TABLE = OdsMeituanMealRow.TABLE;
    private static final Pattern SAFE_SEGMENT = Pattern.compile("[A-Za-z0-9_-][A-Za-z0-9._-]{0,127}");
    private static final Pattern POSITIVE_INTEGER = Pattern.compile("[1-9][0-9]{0,18}");
    private static final long MIN_STATEMENT_BUDGET_MILLIS = 1_000L;

    private static final List<ColumnSchema> EXPECTED_SCHEMA = List.of(
            new ColumnSchema("task_id", "VARCHAR(128)", false, true),
            new ColumnSchema("attempt_id", "VARCHAR(128)", false, true),
            new ColumnSchema("fencing_token", "BIGINT", false, true),
            new ColumnSchema("claim_generation", "BIGINT", false, true),
            new ColumnSchema("callback_type", "VARCHAR(16)", false, false),
            new ColumnSchema("order_id", "VARCHAR(128)", false, false),
            new ColumnSchema("source_app_id", "VARCHAR(64)", false, false),
            new ColumnSchema("poi_code", "VARCHAR(64)", false, false),
            new ColumnSchema("food_done_status", "VARCHAR(16)", true, false),
            new ColumnSchema("on_time_status", "VARCHAR(16)", true, false),
            new ColumnSchema("not_on_time_reason_type", "VARCHAR(32)", true, false),
            new ColumnSchema("meal_updated_at", "VARCHAR(32)", true, false),
            new ColumnSchema("raw_source", "VARCHAR(16)", true, false),
            new ColumnSchema("wm_order_id_view", "VARCHAR(128)", true, false),
            new ColumnSchema("source_event_at", "VARCHAR(32)", false, false),
            new ColumnSchema("input_ref", "VARCHAR(512)", false, false),
            new ColumnSchema("input_version", "VARCHAR(256)", false, false),
            new ColumnSchema("input_content_type", "VARCHAR(128)", false, false),
            new ColumnSchema("raw_payload_sha256", "CHAR(64)", false, false)
    );

    private final DataSource dataSource;
    private final Duration connectionTimeout;

    @Autowired
    public DorisMeituanMealPhysicalReader(
            @Qualifier("dorisDataSource") DataSource dataSource,
            DorisProperties properties
    ) {
        this(dataSource, properties.getDatasource().getConnectionTimeout());
    }

    DorisMeituanMealPhysicalReader(DataSource dataSource, Duration connectionTimeout) {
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
            OdsMeituanMealRow row = readOne(member, locator, deadline, cancellationContext);
            if (rowsByLocator.putIfAbsent(member.physicalLocator(), List.of(toPhysicalRow(row))) != null) {
                throw violation("DORIS_ODS_MEITUAN_MEAL_DUPLICATE_PHYSICAL_LOCATOR");
            }
        }

        ensureActive(deadline, cancellationContext);
        return new MockPhysicalReader(rowsByLocator).read(plan, deadline, cancellationContext);
    }

    private OdsMeituanMealRow readOne(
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
                throw violation("DORIS_ODS_MEITUAN_MEAL_SCHEMA_MISMATCH");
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
                        throw violation("DORIS_ODS_MEITUAN_MEAL_NOT_FOUND");
                    }
                    OdsMeituanMealRow row = mapRow(resultSet);
                    if (resultSet.next()) {
                        throw violation("DORIS_ODS_MEITUAN_MEAL_RESULT_AMBIGUOUS");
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
            throw new IllegalStateException("DORIS_ODS_MEITUAN_MEAL_QUERY_FAILED", exception);
        } catch (IllegalArgumentException exception) {
            throw violation("DORIS_ODS_MEITUAN_MEAL_ROW_INVALID");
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

    private static OdsMeituanMealRow mapRow(ResultSet resultSet) throws SQLException {
        return new OdsMeituanMealRow(
                resultSet.getString("task_id"),
                resultSet.getString("attempt_id"),
                resultSet.getLong("fencing_token"),
                resultSet.getLong("claim_generation"),
                resultSet.getString("callback_type"),
                resultSet.getString("order_id"),
                resultSet.getString("source_app_id"),
                resultSet.getString("poi_code"),
                resultSet.getString("food_done_status"),
                resultSet.getString("on_time_status"),
                resultSet.getString("not_on_time_reason_type"),
                resultSet.getString("meal_updated_at"),
                resultSet.getString("raw_source"),
                resultSet.getString("wm_order_id_view"),
                resultSet.getString("source_event_at"),
                resultSet.getString("input_ref"),
                resultSet.getString("input_version"),
                resultSet.getString("input_content_type"),
                resultSet.getString("raw_payload_sha256"));
    }

    private static Map<String, Object> toPhysicalRow(OdsMeituanMealRow row) {
        Map<String, Object> values = new LinkedHashMap<>();
        values.put("callback_type", row.callbackType());
        values.put("order_id", row.orderId());
        values.put("source_app_id", row.sourceAppId());
        values.put("poi_code", row.poiCode());
        values.put("food_done_status", row.foodDoneStatus());
        values.put("on_time_status", row.onTimeStatus());
        values.put("not_on_time_reason_type", row.notOnTimeReasonType());
        values.put("meal_updated_at", row.mealUpdatedAt());
        values.put("raw_source", row.rawSource());
        values.put("wm_order_id_view", row.wmOrderIdView());
        values.put("source_event_at", row.sourceEventAt());
        return Collections.unmodifiableMap(new LinkedHashMap<>(values));
    }

    private static void verifyManifestSchema(QueryPlanner.PhysicalMember member) {
        if (!OdsMeituanMealRow.schemaDigest().equalsIgnoreCase(member.schemaDigest())) {
            throw violation("DORIS_ODS_MEITUAN_MEAL_SCHEMA_DIGEST_MISMATCH");
        }
    }

    private static void verifyManifestContent(QueryPlanner.PhysicalMember member, OdsMeituanMealRow row) {
        String digest = row.contentDigest();
        String objectVersion = "sha256:" + digest;
        long byteSize = row.canonicalBytes().length;
        if (member.physicalObjectVersion() == null || !objectVersion.equals(member.physicalObjectVersion())) {
            throw violation("DORIS_ODS_MEITUAN_MEAL_PHYSICAL_OBJECT_VERSION_MISMATCH");
        }
        if (member.contentDigest() == null || !digest.equalsIgnoreCase(member.contentDigest())) {
            throw violation("DORIS_ODS_MEITUAN_MEAL_CONTENT_DIGEST_MISMATCH");
        }
        if (member.rowCount() == null || member.rowCount() != 1L) {
            throw violation("DORIS_ODS_MEITUAN_MEAL_ROW_COUNT_MISMATCH");
        }
        if (member.byteSize() == null || member.byteSize() != byteSize) {
            throw violation("DORIS_ODS_MEITUAN_MEAL_BYTE_SIZE_MISMATCH");
        }
    }

    private static ParsedLocator parseAndValidate(QueryPlanner.PhysicalMember member) {
        if (!"OBJECT".equals(member.objectKind())
                || !"DORIS".equals(member.storageEngine())
                || !STORAGE_PROFILE_ID.equals(member.storageProfileId())) {
            throw violation("DORIS_ODS_MEITUAN_MEAL_STORAGE_PROFILE_MISMATCH");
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
                throw new IllegalArgumentException("Doris locator must identify one ODS Meituan Meal row");
            }
            return new ParsedLocator(
                    safeSegment(segments[1]),
                    safeSegment(segments[2]),
                    positiveLong(segments[3]),
                    positiveLong(segments[4]));
        } catch (RuntimeException exception) {
            throw violation("DORIS_ODS_MEITUAN_MEAL_PHYSICAL_LOCATOR_INVALID");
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
