package com.mtx.dataplatform.dataservice.queryexecution.reader;

import com.mtx.dataplatform.contracts.example.DwdFuiouRefundSourceRow;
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
 * 读取富友退款来源事实（{@code dwd_fuiou_refund_source}）。
 */
@Component
@ConditionalOnProperty(prefix = "platform.doris", name = "enabled", havingValue = "true")
public final class DorisDwdFuiouRefundSourcePhysicalReader implements RoutedPhysicalReader {

    static final String SELECT_SQL = """
            SELECT task_id, attempt_id, fencing_token, claim_generation,
                   pay_ssn, pay_tm, mchnt_cd, pay_state, source_pay_ssn, refund_tm, refund_amt,
                   fy_settle, pay_amt, order_no, order_association_kind,
                   original_dataset_version_id, original_task_id, original_attempt_id,
                   original_fencing_token, original_claim_generation, original_content_digest,
                   source_input_ref, source_input_version, source_raw_payload_sha256
            FROM data_platform_poc.dwd_fuiou_refund_source
            WHERE task_id = ?
              AND attempt_id = ?
              AND fencing_token = ?
              AND claim_generation = ?
            LIMIT 2
            """;
    static final String DESCRIBE_SQL = "DESC data_platform_poc.dwd_fuiou_refund_source";
    static final String STORAGE_PROFILE_ID = DwdFuiouRefundSourceRow.STORAGE_PROFILE_ID;

    private static final String DATABASE = "data_platform_poc";
    private static final String TABLE = DwdFuiouRefundSourceRow.TABLE;
    private static final Pattern SAFE_SEGMENT = Pattern.compile("[A-Za-z0-9_-][A-Za-z0-9._-]{0,127}");
    private static final Pattern POSITIVE_INTEGER = Pattern.compile("[1-9][0-9]{0,18}");
    private static final long MIN_STATEMENT_BUDGET_MILLIS = 1_000L;

    private static final List<ColumnSchema> EXPECTED_SCHEMA = List.of(
            new ColumnSchema("task_id", "VARCHAR(128)", false, true),
            new ColumnSchema("attempt_id", "VARCHAR(128)", false, true),
            new ColumnSchema("fencing_token", "BIGINT", false, true),
            new ColumnSchema("claim_generation", "BIGINT", false, true),
            new ColumnSchema("pay_ssn", "VARCHAR(128)", false, false),
            new ColumnSchema("pay_tm", "VARCHAR(32)", false, false),
            new ColumnSchema("mchnt_cd", "VARCHAR(64)", false, false),
            new ColumnSchema("pay_state", "VARCHAR(16)", false, false),
            new ColumnSchema("source_pay_ssn", "VARCHAR(128)", false, false),
            new ColumnSchema("refund_tm", "VARCHAR(32)", false, false),
            new ColumnSchema("refund_amt", "VARCHAR(32)", false, false),
            new ColumnSchema("fy_settle", "VARCHAR(8)", false, false),
            new ColumnSchema("pay_amt", "VARCHAR(32)", false, false),
            new ColumnSchema("order_no", "VARCHAR(128)", false, false),
            new ColumnSchema("order_association_kind", "VARCHAR(32)", false, false),
            new ColumnSchema("original_dataset_version_id", "VARCHAR(128)", false, false),
            new ColumnSchema("original_task_id", "VARCHAR(128)", false, false),
            new ColumnSchema("original_attempt_id", "VARCHAR(128)", false, false),
            new ColumnSchema("original_fencing_token", "VARCHAR(32)", false, false),
            new ColumnSchema("original_claim_generation", "VARCHAR(32)", false, false),
            new ColumnSchema("original_content_digest", "CHAR(64)", false, false),
            new ColumnSchema("source_input_ref", "VARCHAR(512)", false, false),
            new ColumnSchema("source_input_version", "VARCHAR(256)", false, false),
            new ColumnSchema("source_raw_payload_sha256", "CHAR(64)", false, false)
    );

    private final DataSource dataSource;
    private final Duration connectionTimeout;

    @Autowired
    public DorisDwdFuiouRefundSourcePhysicalReader(
            @Qualifier("dorisDataSource") DataSource dataSource,
            DorisProperties properties
    ) {
        this(dataSource, properties.getDatasource().getConnectionTimeout());
    }

    DorisDwdFuiouRefundSourcePhysicalReader(DataSource dataSource, Duration connectionTimeout) {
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
            DwdFuiouRefundSourceRow row = readOne(member, locator, deadline, cancellationContext);
            if (rowsByLocator.putIfAbsent(member.physicalLocator(), List.of(toPhysicalRow(row))) != null) {
                throw violation("DORIS_DWD_FUIOU_REFUND_SOURCE_DUPLICATE_PHYSICAL_LOCATOR");
            }
        }

        ensureActive(deadline, cancellationContext);
        return new MockPhysicalReader(rowsByLocator).read(plan, deadline, cancellationContext);
    }

    private DwdFuiouRefundSourceRow readOne(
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
                throw violation("DORIS_DWD_FUIOU_REFUND_SOURCE_SCHEMA_MISMATCH");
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
                        throw violation("DORIS_DWD_FUIOU_REFUND_SOURCE_NOT_FOUND");
                    }
                    DwdFuiouRefundSourceRow row = mapRow(resultSet);
                    if (resultSet.next()) {
                        throw violation("DORIS_DWD_FUIOU_REFUND_SOURCE_RESULT_AMBIGUOUS");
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
            throw new IllegalStateException("DORIS_DWD_FUIOU_REFUND_SOURCE_QUERY_FAILED", exception);
        } catch (IllegalArgumentException exception) {
            throw violation("DORIS_DWD_FUIOU_REFUND_SOURCE_ROW_INVALID");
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

    private static DwdFuiouRefundSourceRow mapRow(ResultSet resultSet) throws SQLException {
        return new DwdFuiouRefundSourceRow(
                resultSet.getString("task_id"),
                resultSet.getString("attempt_id"),
                resultSet.getLong("fencing_token"),
                resultSet.getLong("claim_generation"),
                resultSet.getString("pay_ssn"),
                resultSet.getString("pay_tm"),
                resultSet.getString("mchnt_cd"),
                resultSet.getString("pay_state"),
                resultSet.getString("source_pay_ssn"),
                resultSet.getString("refund_tm"),
                resultSet.getString("refund_amt"),
                resultSet.getString("fy_settle"),
                resultSet.getString("pay_amt"),
                resultSet.getString("order_no"),
                resultSet.getString("order_association_kind"),
                resultSet.getString("original_dataset_version_id"),
                resultSet.getString("original_task_id"),
                resultSet.getString("original_attempt_id"),
                resultSet.getString("original_fencing_token"),
                resultSet.getString("original_claim_generation"),
                resultSet.getString("original_content_digest"),
                resultSet.getString("source_input_ref"),
                resultSet.getString("source_input_version"),
                resultSet.getString("source_raw_payload_sha256"));
    }

    private static Map<String, Object> toPhysicalRow(DwdFuiouRefundSourceRow row) {
        Map<String, Object> values = new LinkedHashMap<>();
        values.put("pay_ssn", row.paySsn());
        values.put("source_pay_ssn", row.sourcePaySsn());
        values.put("original_dataset_version_id", row.originalDatasetVersionId());
        values.put("refund_tm", row.refundTm());
        values.put("refund_amt", row.refundAmt());
        values.put("order_no", row.orderNo());
        values.put("order_association_kind", row.orderAssociationKind());
        return Collections.unmodifiableMap(new LinkedHashMap<>(values));
    }

    private static void verifyManifestSchema(QueryPlanner.PhysicalMember member) {
        if (!DwdFuiouRefundSourceRow.schemaDigest().equalsIgnoreCase(member.schemaDigest())) {
            throw violation("DORIS_DWD_FUIOU_REFUND_SOURCE_SCHEMA_DIGEST_MISMATCH");
        }
    }

    private static void verifyManifestContent(
            QueryPlanner.PhysicalMember member, DwdFuiouRefundSourceRow row) {
        String digest = row.contentDigest();
        String objectVersion = "sha256:" + digest;
        long byteSize = row.canonicalBytes().length;
        if (member.physicalObjectVersion() == null || !objectVersion.equals(member.physicalObjectVersion())) {
            throw violation("DORIS_DWD_FUIOU_REFUND_SOURCE_PHYSICAL_OBJECT_VERSION_MISMATCH");
        }
        if (member.contentDigest() == null || !digest.equalsIgnoreCase(member.contentDigest())) {
            throw violation("DORIS_DWD_FUIOU_REFUND_SOURCE_CONTENT_DIGEST_MISMATCH");
        }
        if (member.rowCount() == null || member.rowCount() != 1L) {
            throw violation("DORIS_DWD_FUIOU_REFUND_SOURCE_ROW_COUNT_MISMATCH");
        }
        if (member.byteSize() == null || member.byteSize() != byteSize) {
            throw violation("DORIS_DWD_FUIOU_REFUND_SOURCE_BYTE_SIZE_MISMATCH");
        }
    }

    private static ParsedLocator parseAndValidate(QueryPlanner.PhysicalMember member) {
        if (!"OBJECT".equals(member.objectKind())
                || !"DORIS".equals(member.storageEngine())
                || !STORAGE_PROFILE_ID.equals(member.storageProfileId())) {
            throw violation("DORIS_DWD_FUIOU_REFUND_SOURCE_STORAGE_PROFILE_MISMATCH");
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
                throw new IllegalArgumentException("Doris locator must identify one DWD Fuiou refund source row");
            }
            return new ParsedLocator(
                    safeSegment(segments[1]),
                    safeSegment(segments[2]),
                    positiveLong(segments[3]),
                    positiveLong(segments[4]));
        } catch (RuntimeException exception) {
            throw violation("DORIS_DWD_FUIOU_REFUND_SOURCE_PHYSICAL_LOCATOR_INVALID");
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
