package com.mtx.dataplatform.dataservice.queryexecution.reader;

import com.mtx.dataplatform.contracts.example.DwdTaobaoShangouOrderHeaderRow;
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
 * 读取富友支付来源事实（{@code dwd_taobao_shangou_order_header}）。
 */
@Component
@ConditionalOnProperty(prefix = "platform.doris", name = "enabled", havingValue = "true")
public final class DorisDwdTaobaoShangouOrderHeaderPhysicalReader implements RoutedPhysicalReader {

    static final String SELECT_SQL = """
            SELECT task_id, attempt_id, fencing_token, claim_generation,
                   order_id, shop_id, source_app_id, raw_order_status,
                   status_mapping_rule, status_mapping_evidence, total_price_cent,
                   amount_unit, amount_semantics, amount_evidence, join_rule,
                   source_217_dataset_version_id, source_217_task_id, source_217_attempt_id,
                   source_217_fencing_token, source_217_claim_generation, source_217_content_digest,
                   source_detail_dataset_version_id, source_detail_task_id, source_detail_attempt_id,
                   source_detail_fencing_token, source_detail_claim_generation, source_detail_content_digest
            FROM data_platform_poc.dwd_taobao_shangou_order_header
            WHERE task_id = ?
              AND attempt_id = ?
              AND fencing_token = ?
              AND claim_generation = ?
            LIMIT 2
            """;
    static final String DESCRIBE_SQL = "DESC data_platform_poc.dwd_taobao_shangou_order_header";
    static final String STORAGE_PROFILE_ID = DwdTaobaoShangouOrderHeaderRow.STORAGE_PROFILE_ID;

    private static final String DATABASE = "data_platform_poc";
    private static final String TABLE = DwdTaobaoShangouOrderHeaderRow.TABLE;
    private static final Pattern SAFE_SEGMENT = Pattern.compile("[A-Za-z0-9_-][A-Za-z0-9._-]{0,127}");
    private static final Pattern POSITIVE_INTEGER = Pattern.compile("[1-9][0-9]{0,18}");
    private static final long MIN_STATEMENT_BUDGET_MILLIS = 1_000L;

    private static final List<ColumnSchema> EXPECTED_SCHEMA = List.of(
            new ColumnSchema("task_id", "VARCHAR(128)", false, true),
            new ColumnSchema("attempt_id", "VARCHAR(128)", false, true),
            new ColumnSchema("fencing_token", "BIGINT", false, true),
            new ColumnSchema("claim_generation", "BIGINT", false, true),
            new ColumnSchema("order_id", "VARCHAR(128)", false, false),
            new ColumnSchema("shop_id", "VARCHAR(64)", true, false),
            new ColumnSchema("source_app_id", "VARCHAR(64)", false, false),
            new ColumnSchema("raw_order_status", "VARCHAR(64)", false, false),
            new ColumnSchema("status_mapping_rule", "VARCHAR(64)", false, false),
            new ColumnSchema("status_mapping_evidence", "VARCHAR(32)", false, false),
            new ColumnSchema("total_price_cent", "BIGINT", false, false),
            new ColumnSchema("amount_unit", "VARCHAR(16)", false, false),
            new ColumnSchema("amount_semantics", "VARCHAR(64)", false, false),
            new ColumnSchema("amount_evidence", "VARCHAR(32)", false, false),
            new ColumnSchema("join_rule", "VARCHAR(64)", false, false),
            new ColumnSchema("source_217_dataset_version_id", "VARCHAR(128)", false, false),
            new ColumnSchema("source_217_task_id", "VARCHAR(128)", false, false),
            new ColumnSchema("source_217_attempt_id", "VARCHAR(128)", false, false),
            new ColumnSchema("source_217_fencing_token", "VARCHAR(32)", false, false),
            new ColumnSchema("source_217_claim_generation", "VARCHAR(32)", false, false),
            new ColumnSchema("source_217_content_digest", "CHAR(64)", false, false),
            new ColumnSchema("source_detail_dataset_version_id", "VARCHAR(128)", false, false),
            new ColumnSchema("source_detail_task_id", "VARCHAR(128)", false, false),
            new ColumnSchema("source_detail_attempt_id", "VARCHAR(128)", false, false),
            new ColumnSchema("source_detail_fencing_token", "VARCHAR(32)", false, false),
            new ColumnSchema("source_detail_claim_generation", "VARCHAR(32)", false, false),
            new ColumnSchema("source_detail_content_digest", "CHAR(64)", false, false)
    );

    private final DataSource dataSource;
    private final Duration connectionTimeout;

    @Autowired
    public DorisDwdTaobaoShangouOrderHeaderPhysicalReader(
            @Qualifier("dorisDataSource") DataSource dataSource,
            DorisProperties properties
    ) {
        this(dataSource, properties.getDatasource().getConnectionTimeout());
    }

    DorisDwdTaobaoShangouOrderHeaderPhysicalReader(DataSource dataSource, Duration connectionTimeout) {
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
            DwdTaobaoShangouOrderHeaderRow row = readOne(member, locator, deadline, cancellationContext);
            if (rowsByLocator.putIfAbsent(member.physicalLocator(), List.of(toPhysicalRow(row))) != null) {
                throw violation("DORIS_DWD_TAOBAO_SHANGOU_ORDER_HEADER_DUPLICATE_PHYSICAL_LOCATOR");
            }
        }

        ensureActive(deadline, cancellationContext);
        return new MockPhysicalReader(rowsByLocator).read(plan, deadline, cancellationContext);
    }

    private DwdTaobaoShangouOrderHeaderRow readOne(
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
                throw violation("DORIS_DWD_TAOBAO_SHANGOU_ORDER_HEADER_SCHEMA_MISMATCH");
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
                        throw violation("DORIS_DWD_TAOBAO_SHANGOU_ORDER_HEADER_NOT_FOUND");
                    }
                    DwdTaobaoShangouOrderHeaderRow row = mapRow(resultSet);
                    if (resultSet.next()) {
                        throw violation("DORIS_DWD_TAOBAO_SHANGOU_ORDER_HEADER_RESULT_AMBIGUOUS");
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
            throw new IllegalStateException("DORIS_DWD_TAOBAO_SHANGOU_ORDER_HEADER_QUERY_FAILED", exception);
        } catch (IllegalArgumentException exception) {
            throw violation("DORIS_DWD_TAOBAO_SHANGOU_ORDER_HEADER_ROW_INVALID");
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

    private static DwdTaobaoShangouOrderHeaderRow mapRow(ResultSet resultSet) throws SQLException {
        return new DwdTaobaoShangouOrderHeaderRow(
                resultSet.getString("task_id"),
                resultSet.getString("attempt_id"),
                resultSet.getLong("fencing_token"),
                resultSet.getLong("claim_generation"),
                resultSet.getString("order_id"),
                resultSet.getString("shop_id"),
                resultSet.getString("source_app_id"),
                resultSet.getString("raw_order_status"),
                resultSet.getString("status_mapping_rule"),
                resultSet.getString("status_mapping_evidence"),
                resultSet.getObject("total_price_cent", Long.class),
                resultSet.getString("amount_unit"),
                resultSet.getString("amount_semantics"),
                resultSet.getString("amount_evidence"),
                resultSet.getString("join_rule"),
                resultSet.getString("source_217_dataset_version_id"),
                resultSet.getString("source_217_task_id"),
                resultSet.getString("source_217_attempt_id"),
                resultSet.getString("source_217_fencing_token"),
                resultSet.getString("source_217_claim_generation"),
                resultSet.getString("source_217_content_digest"),
                resultSet.getString("source_detail_dataset_version_id"),
                resultSet.getString("source_detail_task_id"),
                resultSet.getString("source_detail_attempt_id"),
                resultSet.getString("source_detail_fencing_token"),
                resultSet.getString("source_detail_claim_generation"),
                resultSet.getString("source_detail_content_digest"));
    }

    private static Map<String, Object> toPhysicalRow(DwdTaobaoShangouOrderHeaderRow row) {
        Map<String, Object> values = new LinkedHashMap<>();
        values.put("order_id", row.orderId());
        values.put("shop_id", row.shopId());
        values.put("source_app_id", row.sourceAppId());
        values.put("raw_order_status", row.rawOrderStatus());
        values.put("status_mapping_rule", row.statusMappingRule());
        values.put("status_mapping_evidence", row.statusMappingEvidence());
        values.put("total_price_cent", row.totalPriceCent());
        values.put("amount_unit", row.amountUnit());
        values.put("amount_semantics", row.amountSemantics());
        values.put("amount_evidence", row.amountEvidence());
        values.put("join_rule", row.joinRule());
        return Collections.unmodifiableMap(new LinkedHashMap<>(values));
    }

    private static void verifyManifestSchema(QueryPlanner.PhysicalMember member) {
        if (!DwdTaobaoShangouOrderHeaderRow.schemaDigest().equalsIgnoreCase(member.schemaDigest())) {
            throw violation("DORIS_DWD_TAOBAO_SHANGOU_ORDER_HEADER_SCHEMA_DIGEST_MISMATCH");
        }
    }

    private static void verifyManifestContent(
            QueryPlanner.PhysicalMember member, DwdTaobaoShangouOrderHeaderRow row) {
        String digest = row.contentDigest();
        String objectVersion = "sha256:" + digest;
        long byteSize = row.canonicalBytes().length;
        if (member.physicalObjectVersion() == null || !objectVersion.equals(member.physicalObjectVersion())) {
            throw violation("DORIS_DWD_TAOBAO_SHANGOU_ORDER_HEADER_PHYSICAL_OBJECT_VERSION_MISMATCH");
        }
        if (member.contentDigest() == null || !digest.equalsIgnoreCase(member.contentDigest())) {
            throw violation("DORIS_DWD_TAOBAO_SHANGOU_ORDER_HEADER_CONTENT_DIGEST_MISMATCH");
        }
        if (member.rowCount() == null || member.rowCount() != 1L) {
            throw violation("DORIS_DWD_TAOBAO_SHANGOU_ORDER_HEADER_ROW_COUNT_MISMATCH");
        }
        if (member.byteSize() == null || member.byteSize() != byteSize) {
            throw violation("DORIS_DWD_TAOBAO_SHANGOU_ORDER_HEADER_BYTE_SIZE_MISMATCH");
        }
    }

    private static ParsedLocator parseAndValidate(QueryPlanner.PhysicalMember member) {
        if (!"OBJECT".equals(member.objectKind())
                || !"DORIS".equals(member.storageEngine())
                || !STORAGE_PROFILE_ID.equals(member.storageProfileId())) {
            throw violation("DORIS_DWD_TAOBAO_SHANGOU_ORDER_HEADER_STORAGE_PROFILE_MISMATCH");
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
                throw new IllegalArgumentException("Doris locator must identify one DWD Taobao order header row");
            }
            return new ParsedLocator(
                    safeSegment(segments[1]),
                    safeSegment(segments[2]),
                    positiveLong(segments[3]),
                    positiveLong(segments[4]));
        } catch (RuntimeException exception) {
            throw violation("DORIS_DWD_TAOBAO_SHANGOU_ORDER_HEADER_PHYSICAL_LOCATOR_INVALID");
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
