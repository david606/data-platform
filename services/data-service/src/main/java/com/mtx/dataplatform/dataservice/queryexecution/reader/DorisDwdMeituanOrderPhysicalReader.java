package com.mtx.dataplatform.dataservice.queryexecution.reader;

import com.mtx.dataplatform.contracts.example.DwdMeituanOrderRow;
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
import java.math.BigDecimal;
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
 * 读取 Worker Runtime 写入的美团订单 DWD 物理行（{@code dwd_meituan_order}）。
 *
 * <p>与 {@link DorisMeituanOrderPhysicalReader} 结构对称：Locator 只携带固定表上的
 * Claim 四元组；数据库、表、列和连接均由本 Reader 固定或由受控 DataSource 提供。
 * Manifest 的 Schema、摘要、字节数和行数证据必须与物理行一致，
 * 之后复用统一逻辑 Reader 的过滤、排序和分页语义。</p>
 *
 * <p><b>本表同样含可空列</b>，因此：</p>
 * <ol>
 *   <li>可空列用 {@code getObject(column, Long.class)} 读取，NULL 保持为 {@code null}；
 *       若用 {@code getLong}，NULL 会被静默读成 0，等于伪造金额。</li>
 *   <li>构造投影行时<b>不能</b>用 {@code Map.copyOf}：它遇到 {@code null} 值会抛 NPE。
 *       这里改用 {@code Collections.unmodifiableMap(new LinkedHashMap<>(...))}。</li>
 * </ol>
 *
 * <p>隔离性：本 Reader 只声明自己的 Storage Profile {@code doris-example-dwd-meituan-order-v1}，
 * 不读取、不修改 ODS 数据集或 POC 数据集的任何数据或注册状态。</p>
 */
@Component
@ConditionalOnProperty(prefix = "platform.doris", name = "enabled", havingValue = "true")
public final class DorisDwdMeituanOrderPhysicalReader implements RoutedPhysicalReader {

    static final String SELECT_SQL = """
            SELECT task_id, attempt_id, fencing_token, claim_generation,
                   order_id, source_app_id, poi_code, poi_name,
                   raw_status, order_status, status_mapping_evidence, raw_pay_type,
                   total_amount_yuan, original_amount_yuan, shipping_fee_yuan,
                   online_payment_cent, poi_receive_cent, logistics_fee_cent, platform_service_fee_cent,
                   item_count, order_created_at, source_event_at, source_updated_at,
                   source_task_id, source_attempt_id, source_raw_payload_sha256
            FROM data_platform_poc.dwd_meituan_order
            WHERE task_id = ?
              AND attempt_id = ?
              AND fencing_token = ?
              AND claim_generation = ?
            LIMIT 2
            """;
    static final String DESCRIBE_SQL = "DESC data_platform_poc.dwd_meituan_order";
    static final String STORAGE_PROFILE_ID = DwdMeituanOrderRow.STORAGE_PROFILE_ID;

    private static final String DATABASE = "data_platform_poc";
    private static final String TABLE = DwdMeituanOrderRow.TABLE;
    private static final Pattern SAFE_SEGMENT = Pattern.compile("[A-Za-z0-9_-][A-Za-z0-9._-]{0,127}");
    private static final Pattern POSITIVE_INTEGER = Pattern.compile("[1-9][0-9]{0,18}");
    private static final long MIN_STATEMENT_BUDGET_MILLIS = 1_000L;

    private static final List<ColumnSchema> EXPECTED_SCHEMA = List.of(
            new ColumnSchema("task_id", "VARCHAR(128)", false, true),
            new ColumnSchema("attempt_id", "VARCHAR(128)", false, true),
            new ColumnSchema("fencing_token", "BIGINT", false, true),
            new ColumnSchema("claim_generation", "BIGINT", false, true),
            new ColumnSchema("order_id", "VARCHAR(128)", false, false),
            new ColumnSchema("source_app_id", "VARCHAR(64)", false, false),
            new ColumnSchema("poi_code", "VARCHAR(64)", false, false),
            new ColumnSchema("poi_name", "VARCHAR(256)", true, false),
            new ColumnSchema("raw_status", "VARCHAR(16)", false, false),
            new ColumnSchema("order_status", "VARCHAR(32)", false, false),
            new ColumnSchema("status_mapping_evidence", "VARCHAR(32)", false, false),
            new ColumnSchema("raw_pay_type", "VARCHAR(16)", false, false),
            new ColumnSchema("total_amount_yuan", "DECIMAL(18,2)", false, false),
            new ColumnSchema("original_amount_yuan", "DECIMAL(18,2)", false, false),
            new ColumnSchema("shipping_fee_yuan", "DECIMAL(18,2)", false, false),
            new ColumnSchema("online_payment_cent", "BIGINT", true, false),
            new ColumnSchema("poi_receive_cent", "BIGINT", true, false),
            new ColumnSchema("logistics_fee_cent", "BIGINT", true, false),
            new ColumnSchema("platform_service_fee_cent", "BIGINT", true, false),
            new ColumnSchema("item_count", "INT", false, false),
            new ColumnSchema("order_created_at", "VARCHAR(32)", false, false),
            new ColumnSchema("source_event_at", "VARCHAR(32)", false, false),
            new ColumnSchema("source_updated_at", "VARCHAR(32)", true, false),
            new ColumnSchema("source_task_id", "VARCHAR(128)", false, false),
            new ColumnSchema("source_attempt_id", "VARCHAR(128)", false, false),
            new ColumnSchema("source_raw_payload_sha256", "CHAR(64)", false, false)
    );

    private final DataSource dataSource;
    private final Duration connectionTimeout;

    @Autowired
    public DorisDwdMeituanOrderPhysicalReader(
            @Qualifier("dorisDataSource") DataSource dataSource,
            DorisProperties properties
    ) {
        this(dataSource, properties.getDatasource().getConnectionTimeout());
    }

    DorisDwdMeituanOrderPhysicalReader(DataSource dataSource, Duration connectionTimeout) {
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
            DwdMeituanOrderRow row = readOne(member, locator, deadline, cancellationContext);
            if (rowsByLocator.putIfAbsent(member.physicalLocator(), List.of(toPhysicalRow(row))) != null) {
                throw violation("DORIS_DWD_MEITUAN_ORDER_DUPLICATE_PHYSICAL_LOCATOR");
            }
        }

        ensureActive(deadline, cancellationContext);
        // 复用统一过滤、排序、分页与结果上限规则，避免形成第二套查询语义。
        return new MockPhysicalReader(rowsByLocator).read(plan, deadline, cancellationContext);
    }

    private DwdMeituanOrderRow readOne(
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
                throw violation("DORIS_DWD_MEITUAN_ORDER_SCHEMA_MISMATCH");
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
                        throw violation("DORIS_DWD_MEITUAN_ORDER_NOT_FOUND");
                    }
                    DwdMeituanOrderRow row = mapRow(resultSet);
                    if (resultSet.next()) {
                        throw violation("DORIS_DWD_MEITUAN_ORDER_RESULT_AMBIGUOUS");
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
            throw new IllegalStateException("DORIS_DWD_MEITUAN_ORDER_QUERY_FAILED", exception);
        } catch (IllegalArgumentException exception) {
            throw violation("DORIS_DWD_MEITUAN_ORDER_ROW_INVALID");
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

    private static DwdMeituanOrderRow mapRow(ResultSet resultSet) throws SQLException {
        return new DwdMeituanOrderRow(
                resultSet.getString("task_id"),
                resultSet.getString("attempt_id"),
                resultSet.getLong("fencing_token"),
                resultSet.getLong("claim_generation"),
                resultSet.getString("order_id"),
                resultSet.getString("source_app_id"),
                resultSet.getString("poi_code"),
                resultSet.getString("poi_name"),
                resultSet.getString("raw_status"),
                resultSet.getString("order_status"),
                resultSet.getString("status_mapping_evidence"),
                resultSet.getString("raw_pay_type"),
                resultSet.getString("total_amount_yuan"),
                resultSet.getString("original_amount_yuan"),
                resultSet.getString("shipping_fee_yuan"),
                // 可空列：getObject 保留 NULL，getLong 会把 NULL 读成 0。
                resultSet.getObject("online_payment_cent", Long.class),
                resultSet.getObject("poi_receive_cent", Long.class),
                resultSet.getObject("logistics_fee_cent", Long.class),
                resultSet.getObject("platform_service_fee_cent", Long.class),
                resultSet.getInt("item_count"),
                resultSet.getString("order_created_at"),
                resultSet.getString("source_event_at"),
                resultSet.getString("source_updated_at"),
                resultSet.getString("source_task_id"),
                resultSet.getString("source_attempt_id"),
                resultSet.getString("source_raw_payload_sha256"));
    }

    /**
     * 构造投影行。
     *
     * <p><b>不能用 {@code Map.copyOf}</b>：本表有可空列，{@code Map.copyOf} 遇到 {@code null}
     * 值会抛 NPE，使「来源未提供」的合法行读不出来。这里保留 {@code null}，
     * 由查询响应序列化为 JSON {@code null}。</p>
     */
    private static Map<String, Object> toPhysicalRow(DwdMeituanOrderRow row) {
        Map<String, Object> values = new LinkedHashMap<>();
        values.put("order_id", row.orderId());
        values.put("source_app_id", row.sourceAppId());
        values.put("poi_code", row.poiCode());
        values.put("poi_name", row.poiName());
        values.put("raw_status", row.rawStatus());
        values.put("order_status", row.orderStatus());
        values.put("status_mapping_evidence", row.statusMappingEvidence());
        values.put("raw_pay_type", row.rawPayType());
        // 契约把金额声明为 DECIMAL(18,2)，因此投影值必须是数值而不是文本。
        values.put("total_amount_yuan", new BigDecimal(row.totalAmountYuan()));
        values.put("original_amount_yuan", new BigDecimal(row.originalAmountYuan()));
        values.put("shipping_fee_yuan", new BigDecimal(row.shippingFeeYuan()));
        values.put("online_payment_cent", row.onlinePaymentCent());
        values.put("poi_receive_cent", row.poiReceiveCent());
        values.put("logistics_fee_cent", row.logisticsFeeCent());
        values.put("platform_service_fee_cent", row.platformServiceFeeCent());
        values.put("item_count", row.itemCount());
        values.put("order_created_at", row.orderCreatedAt());
        values.put("source_event_at", row.sourceEventAt());
        values.put("source_updated_at", row.sourceUpdatedAt());
        values.put("source_task_id", row.sourceTaskId());
        values.put("source_attempt_id", row.sourceAttemptId());
        values.put("source_raw_payload_sha256", row.sourceRawPayloadSha256());
        return Collections.unmodifiableMap(new LinkedHashMap<>(values));
    }

    private static void verifyManifestSchema(QueryPlanner.PhysicalMember member) {
        if (!DwdMeituanOrderRow.schemaDigest().equalsIgnoreCase(member.schemaDigest())) {
            throw violation("DORIS_DWD_MEITUAN_ORDER_SCHEMA_DIGEST_MISMATCH");
        }
    }

    private static void verifyManifestContent(QueryPlanner.PhysicalMember member, DwdMeituanOrderRow row) {
        String digest = row.contentDigest();
        String objectVersion = "sha256:" + digest;
        long byteSize = row.canonicalBytes().length;
        if (member.physicalObjectVersion() == null || !objectVersion.equals(member.physicalObjectVersion())) {
            throw violation("DORIS_DWD_MEITUAN_ORDER_PHYSICAL_OBJECT_VERSION_MISMATCH");
        }
        if (member.contentDigest() == null || !digest.equalsIgnoreCase(member.contentDigest())) {
            throw violation("DORIS_DWD_MEITUAN_ORDER_CONTENT_DIGEST_MISMATCH");
        }
        if (member.rowCount() == null || member.rowCount() != 1L) {
            throw violation("DORIS_DWD_MEITUAN_ORDER_ROW_COUNT_MISMATCH");
        }
        if (member.byteSize() == null || member.byteSize() != byteSize) {
            throw violation("DORIS_DWD_MEITUAN_ORDER_BYTE_SIZE_MISMATCH");
        }
    }

    private static ParsedLocator parseAndValidate(QueryPlanner.PhysicalMember member) {
        if (!"OBJECT".equals(member.objectKind())
                || !"DORIS".equals(member.storageEngine())
                || !STORAGE_PROFILE_ID.equals(member.storageProfileId())) {
            throw violation("DORIS_DWD_MEITUAN_ORDER_STORAGE_PROFILE_MISMATCH");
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
                throw new IllegalArgumentException("Doris locator must identify one DWD Meituan Order row");
            }
            return new ParsedLocator(
                    safeSegment(segments[1]),
                    safeSegment(segments[2]),
                    positiveLong(segments[3]),
                    positiveLong(segments[4]));
        } catch (RuntimeException exception) {
            throw violation("DORIS_DWD_MEITUAN_ORDER_PHYSICAL_LOCATOR_INVALID");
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
