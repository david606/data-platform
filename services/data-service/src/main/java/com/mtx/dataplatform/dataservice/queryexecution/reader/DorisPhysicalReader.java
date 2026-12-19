package com.mtx.dataplatform.dataservice.queryexecution.reader;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.poc.PocReadModel;
import com.mtx.dataplatform.contracts.poc.WorkerOutputContentContract;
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
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.SQLTimeoutException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * 读取 Doris POC 中由 Worker 保存的原始输出。
 *
 * <p>Locator 只能提供固定 poc_events 表的一条 Claim 身份；它不能决定数据库、表、连接地址或凭证。
 * SQL 标识符全部固定，四段身份只通过 PreparedStatement 绑定。读取到的 output_content 必须与
 * Manifest 的版本、摘要、字节数和 Schema 指纹一致，然后按 LocalFile Reader 使用的
 * {"rows":[...]} 协议解码，并复用同一套逻辑过滤、排序、分页和结果上限实现。</p>
 *
 * <p>JDBC Statement 超时按剩余 Deadline 向下取整为整秒；不足一秒时拒绝启动 SQL。
 * 连接池等待使用固定 connectionTimeout，因此执行前保守预留连接等待上限和至少一秒 SQL 预算。
 * 当前 QueryCancellationContext 没有驱动回调，故本 Reader 不声称支持执行中的客户端断开取消。</p>
 */
@Component
@ConditionalOnProperty(prefix = "platform.doris", name = "enabled", havingValue = "true")
public final class DorisPhysicalReader implements RoutedPhysicalReader {

    static final String SELECT_SQL = """
            SELECT output_content
            FROM data_platform_poc.poc_events
            WHERE task_id = ?
              AND attempt_id = ?
              AND fencing_token = ?
              AND claim_generation = ?
            LIMIT 2
            """;

    static final String STORAGE_PROFILE_ID = "doris-poc-events-v1";
    static final String SCHEMA_FINGERPRINT_SOURCE = "worker-runtime-simulation-output/v1";
    static final int MAX_CONTENT_BYTES = 10_485_760;

    private static final Pattern SAFE_SEGMENT = Pattern.compile("[A-Za-z0-9_-][A-Za-z0-9._-]{0,127}");
    private static final Pattern POSITIVE_INTEGER = Pattern.compile("[1-9][0-9]{0,18}");
    private static final String DATABASE = "data_platform_poc";
    private static final String TABLE = "poc_events";
    private static final long MIN_STATEMENT_BUDGET_MILLIS = 1_000L;

    private final DataSource dataSource;
    private final ObjectMapper mapper;
    private final Duration connectionTimeout;
    private final String expectedSchemaDigest;

    @Autowired
    public DorisPhysicalReader(
            @Qualifier("dorisDataSource") DataSource dataSource,
            DorisProperties properties,
            ObjectMapper mapper
    ) {
        this(dataSource, mapper, properties.getDatasource().getConnectionTimeout());
    }

    DorisPhysicalReader(DataSource dataSource, ObjectMapper mapper, Duration connectionTimeout) {
        this.dataSource = Objects.requireNonNull(dataSource, "dataSource");
        this.mapper = Objects.requireNonNull(mapper, "mapper");
        this.connectionTimeout = Objects.requireNonNull(connectionTimeout, "connectionTimeout");
        this.expectedSchemaDigest = sha256Hex(SCHEMA_FINGERPRINT_SOURCE.getBytes(StandardCharsets.UTF_8));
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
            String content = readOutputContent(locator, deadline, cancellationContext);
            List<Map<String, Object>> rows = decodeRows(member, content);
            if (rowsByLocator.putIfAbsent(member.physicalLocator(), rows) != null) {
                throw readerViolation("DORIS_DUPLICATE_PHYSICAL_LOCATOR");
            }
        }

        ensureActive(deadline, cancellationContext);
        // 与 LOCAL_FILE 共用既有过滤、排序、分页和结果上限语义，不在 Doris Adapter 中复制查询规则。
        return new MockPhysicalReader(rowsByLocator).read(plan, deadline, cancellationContext);
    }

    private String readOutputContent(
            ParsedLocator locator,
            QueryExecutionDeadline deadline,
            QueryCancellationContext cancellationContext
    ) {
        // Hikari connectionTimeout 是固定池级等待上限；预留该上限和至少一秒 SQL 执行预算。
        long minimumBudgetMillis = connectionTimeout.toMillis() + MIN_STATEMENT_BUDGET_MILLIS;
        if (deadline.remainingMillis() <= minimumBudgetMillis) {
            timeout(cancellationContext);
        }

        try (Connection connection = dataSource.getConnection()) {
            ensureActive(deadline, cancellationContext);
            long remainingSeconds = deadline.remainingNanos() / 1_000_000_000L;
            if (remainingSeconds < 1) {
                timeout(cancellationContext);
            }
            int queryTimeoutSeconds = Math.toIntExact(remainingSeconds);

            try (PreparedStatement statement = connection.prepareStatement(SELECT_SQL)) {
                statement.setQueryTimeout(queryTimeoutSeconds);
                statement.setMaxRows(2);
                statement.setString(1, locator.taskId());
                statement.setString(2, locator.attemptId());
                statement.setLong(3, locator.fencingToken());
                statement.setLong(4, locator.claimGeneration());

                try (ResultSet resultSet = statement.executeQuery()) {
                    ensureActive(deadline, cancellationContext);
                    if (!resultSet.next()) {
                        throw readerViolation("DORIS_OBJECT_NOT_FOUND");
                    }
                    String content = resultSet.getString("output_content");
                    if (resultSet.next()) {
                        throw readerViolation("DORIS_RESULT_AMBIGUOUS");
                    }
                    ensureActive(deadline, cancellationContext);
                    if (content == null) {
                        throw readerViolation("DORIS_OUTPUT_CONTENT_NULL");
                    }
                    return content;
                }
            }
        } catch (SQLTimeoutException exception) {
            timeout(cancellationContext, exception);
            throw new IllegalStateException("unreachable");
        } catch (SQLException exception) {
            if (deadline.isExpired()) {
                timeout(cancellationContext, exception);
            }
            throw new IllegalStateException("DORIS_QUERY_FAILED", exception);
        }
    }

    private List<Map<String, Object>> decodeRows(QueryPlanner.PhysicalMember member, String content) {
        // 先按 Schema Digest 分派：v2 使用共享严格内容契约；v1 保持历史 Manifest 的读取语义。
        boolean workerOutputV2 = member.schemaDigest() != null
                && member.schemaDigest().equalsIgnoreCase(PocReadModel.workerOutputSchemaDigestV2());
        final byte[] bytes;
        if (workerOutputV2) {
            try {
                bytes = WorkerOutputContentContract.utf8Bytes(content);
            } catch (WorkerOutputContentContract.WorkerOutputContentException exception) {
                throw readerViolation(exception.code());
            }
        } else {
            bytes = content.getBytes(StandardCharsets.UTF_8);
        }
        if (bytes.length < 1 || bytes.length > MAX_CONTENT_BYTES) {
            throw readerViolation("DORIS_OUTPUT_SIZE_INVALID");
        }

        String digest = sha256Hex(bytes);
        if (member.physicalObjectVersion() == null
                || !member.physicalObjectVersion().equals("sha256:" + digest)) {
            throw readerViolation("DORIS_PHYSICAL_OBJECT_VERSION_MISMATCH");
        }
        if (member.contentDigest() == null || !member.contentDigest().equalsIgnoreCase(digest)) {
            throw readerViolation("DORIS_CONTENT_DIGEST_MISMATCH");
        }
        if (member.byteSize() != null && member.byteSize() != bytes.length) {
            throw readerViolation("DORIS_BYTE_SIZE_MISMATCH");
        }
        if (workerOutputV2) {
            return decodeWorkerOutputV2(member, bytes);
        }
        if (member.schemaDigest() == null || !member.schemaDigest().equalsIgnoreCase(expectedSchemaDigest)) {
            throw readerViolation("DORIS_SCHEMA_DIGEST_MISMATCH");
        }
        return decodeLegacyRows(member, content);
    }

    private static List<Map<String, Object>> decodeWorkerOutputV2(QueryPlanner.PhysicalMember member, byte[] bytes) {
        final WorkerOutputContentContract.Decoded decoded;
        try {
            decoded = WorkerOutputContentContract.decode(bytes);
        } catch (WorkerOutputContentContract.WorkerOutputContentException exception) {
            throw readerViolation(exception.code());
        }
        if (member.rowCount() == null || member.rowCount() != decoded.rowCount()) {
            throw readerViolation("WORKER_OUTPUT_ROW_COUNT_MISMATCH");
        }
        return List.copyOf(decoded.rows());
    }

    /**
     * v1 历史输出只有在恰好符合 {"rows":[object...]} 时才可查询；
     * 不透明内容明确失败，不能被当作空结果，也不会套用 v2 的 order_id 契约。
     */
    private List<Map<String, Object>> decodeLegacyRows(QueryPlanner.PhysicalMember member, String content) {
        final List<Map<String, Object>> rows;
        try {
            JsonNode document = mapper.readTree(content);
            if (document == null || !document.isObject()
                    || !document.has("rows") || !document.get("rows").isArray()) {
                throw readerViolation(WorkerOutputContentContract.V1_CONTENT_NOT_QUERYABLE);
            }
            rows = mapper.convertValue(
                    document.get("rows"), new TypeReference<List<Map<String, Object>>>() { });
        } catch (IOException | IllegalArgumentException exception) {
            throw readerViolation(WorkerOutputContentContract.V1_CONTENT_NOT_QUERYABLE);
        }
        if (rows.stream().anyMatch(Objects::isNull)) {
            throw readerViolation(WorkerOutputContentContract.V1_CONTENT_NOT_QUERYABLE);
        }
        if (member.rowCount() != null && member.rowCount() != rows.size()) {
            throw readerViolation("DORIS_ROW_COUNT_MISMATCH");
        }
        return List.copyOf(rows);
    }

    private static ParsedLocator parseAndValidate(QueryPlanner.PhysicalMember member) {
        if (!"OBJECT".equals(member.objectKind())) {
            throw readerViolation("DORIS_READER_SUPPORTS_OBJECT_MEMBERS_ONLY");
        }
        if (!"DORIS".equals(member.storageEngine())
                || !STORAGE_PROFILE_ID.equals(member.storageProfileId())) {
            throw readerViolation("DORIS_STORAGE_PROFILE_MISMATCH");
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
            String rawPath = uri.getRawPath();
            if (rawPath == null || !rawPath.startsWith("/")
                    || rawPath.endsWith("/") || rawPath.contains("%")) {
                throw new IllegalArgumentException("Doris locator path is not canonical");
            }
            String[] segments = rawPath.substring(1).split("/", -1);
            if (segments.length != 5 || !TABLE.equals(segments[0])) {
                throw new IllegalArgumentException("Doris locator must identify one poc_events row");
            }
            String taskId = requireSafeSegment(segments[1]);
            String attemptId = requireSafeSegment(segments[2]);
            long fencingToken = positiveLong(segments[3]);
            long claimGeneration = positiveLong(segments[4]);
            return new ParsedLocator(taskId, attemptId, fencingToken, claimGeneration);
        } catch (RuntimeException exception) {
            throw readerViolation("DORIS_PHYSICAL_LOCATOR_INVALID");
        }
    }

    private static String requireSafeSegment(String value) {
        if (value == null || !SAFE_SEGMENT.matcher(value).matches()) {
            throw new IllegalArgumentException("Unsafe Doris locator segment");
        }
        return value;
    }

    private static long positiveLong(String value) {
        if (value == null || !POSITIVE_INTEGER.matcher(value).matches()) {
            throw new IllegalArgumentException("Doris locator identity must be positive");
        }
        return Long.parseLong(value);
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

    private static QueryExecutionService.ReaderContractViolationException readerViolation(String code) {
        return new QueryExecutionService.ReaderContractViolationException(code);
    }

    private static String sha256Hex(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }

    private record ParsedLocator(
            String taskId,
            String attemptId,
            long fencingToken,
            long claimGeneration
    ) {
    }
}
