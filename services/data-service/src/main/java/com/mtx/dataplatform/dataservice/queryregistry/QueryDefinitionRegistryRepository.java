package com.mtx.dataplatform.dataservice.queryregistry;

import com.mtx.dataplatform.contracts.DatasetReadContractIdentity;
import com.mtx.dataplatform.contracts.QueryDefinition;
import com.mtx.dataplatform.contracts.QueryDefinitionDigestCalculator;
import com.mtx.dataplatform.dataservice.queryexecution.QueryExecutionDeadline;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.jdbc.core.ResultSetExtractor;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.SQLTimeoutException;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.HexFormat;
import java.util.IdentityHashMap;
import java.util.Set;
import java.util.Objects;
import java.util.Optional;

/**
 * Data Service Query Definition Registry persistence boundary.
 *
 * <p>Registration is serialized by the unique version key and performed in one transaction.
 * An existing version is accepted only when its digest and canonical content match; this
 * repository never updates an existing definition body or resolves an implicit latest version.</p>
 */
@Repository
public class QueryDefinitionRegistryRepository {

    private static final String INSERT_QUERY_IDENTITY_SQL = """
            INSERT IGNORE INTO query_definition (dataset_id, query_id, created_at)
            VALUES (?, ?, UTC_TIMESTAMP(6))
            """;

    private static final String INSERT_QUERY_VERSION_SQL = """
            INSERT IGNORE INTO query_definition_version (
                dataset_id, query_id, query_version, digest_profile, query_digest, canonical_content,
                contract_id, contract_version, schema_version, contract_digest, status, state_revision,
                registered_at, updated_at
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'DRAFT', 0, UTC_TIMESTAMP(6), UTC_TIMESTAMP(6))
            """;

    private static final String FIND_EXACT_SQL = """
            SELECT dataset_id, query_id, query_version, digest_profile, query_digest, canonical_content,
                   contract_id, contract_version, schema_version, contract_digest, status, state_revision,
                   registered_at, updated_at, published_at, deprecated_at, retired_at
            FROM query_definition_version
            WHERE dataset_id = ? AND query_id = ? AND query_version = ?
            """;

    private static final String LOCK_EXACT_SQL = FIND_EXACT_SQL + " FOR UPDATE";

    private final JdbcTemplate jdbcTemplate;
    private final TransactionTemplate transactionTemplate;

    /** Hikari 从连接池借出连接时允许等待的最长时间，单位为毫秒。默认值为 1000 毫秒，为 3000 毫秒级 Query Definition 预算保留足够的 JDBC 查询时间。 */
    @Value("${spring.datasource.hikari.connection-timeout:1000}")
    private long hikariConnectionTimeoutMillis = 1000L;
    private final QueryDefinitionDigestCalculator digestCalculator = new QueryDefinitionDigestCalculator();

    public QueryDefinitionRegistryRepository(
            JdbcTemplate jdbcTemplate,
            PlatformTransactionManager transactionManager
    ) {
        this.jdbcTemplate = Objects.requireNonNull(jdbcTemplate, "jdbcTemplate");
        this.transactionTemplate = new TransactionTemplate(
                Objects.requireNonNull(transactionManager, "transactionManager"));
    }

    /**
     * Registers an immutable exact version. Concurrent first writers converge on the unique key;
     * a second body for the same identity is rejected instead of silently replacing the first.
     */
    public RegistrationResult register(QueryDefinition definition) {
        Objects.requireNonNull(definition, "definition");
        DatasetReadContractIdentity contract = definition.contractIdentity();
        String canonicalContent = digestCalculator.canonicalContent(definition);
        byte[] digest = HexFormat.of().parseHex(digestCalculator.calculate(definition));
        byte[] contractDigest = HexFormat.of().parseHex(contract.contractDigest());

        RegistrationResult result = transactionTemplate.execute(status -> {
            jdbcTemplate.update(INSERT_QUERY_IDENTITY_SQL, contract.datasetId(), definition.queryId());
            int inserted = jdbcTemplate.update(
                    INSERT_QUERY_VERSION_SQL,
                    contract.datasetId(),
                    definition.queryId(),
                    definition.queryVersion(),
                    QueryDefinitionDigestCalculator.PROFILE,
                    digest,
                    canonicalContent,
                    contract.contractId(),
                    contract.contractVersion(),
                    contract.schemaVersion(),
                    contractDigest
            );

            StoredQueryDefinition stored = findExact(LOCK_EXACT_SQL,
                    contract.datasetId(), definition.queryId(), definition.queryVersion())
                    .orElseThrow(() -> new IllegalStateException(
                            "Query Definition version missing after registration attempt"));

            if (!HexFormat.of().formatHex(digest).equals(stored.queryDigest())
                    || !canonicalContent.equals(stored.canonicalContent())) {
                throw new QueryDefinitionVersionConflictException(
                        contract.datasetId(), definition.queryId(), definition.queryVersion());
            }
            return new RegistrationResult(inserted == 1, stored);
        });
        if (result == null) {
            throw new IllegalStateException("Query Definition registration transaction produced no result");
        }
        return result;
    }

    /** Resolves only the supplied dataset/query/version tuple; no latest-version fallback exists. */
    public Optional<StoredQueryDefinition> findExact(
            String datasetId,
            String queryId,
            String queryVersion
    ) {
        requireText(datasetId, "datasetId");
        requireText(queryId, "queryId");
        requireText(queryVersion, "queryVersion");
        return findExact(FIND_EXACT_SQL, datasetId, queryId, queryVersion);
    }


    /**
     * 在查询执行预算内解析精确版本；先为连接池最长等待时间和至少一秒 JDBC 查询时间预留预算，
     * 获取连接后再按实际剩余时间设置 Statement 超时。
     */
    public Optional<StoredQueryDefinition> findExact(
            String datasetId,
            String queryId,
            String queryVersion,
            QueryExecutionDeadline deadline
    ) {
        requireText(datasetId, "datasetId");
        requireText(queryId, "queryId");
        requireText(queryVersion, "queryVersion");
        Objects.requireNonNull(deadline, "deadline");

        // Hikari 的 connection-timeout 是连接池级固定等待上限，不能按单次请求动态修改。
        // 因此在借连接前预留完整连接等待上限及至少一秒的 JDBC 查询预算；预算不足时保守拒绝，
        // 避免连接池等待耗尽请求预算后，仍然启动一个无法设置有效整秒超时的 SQL。
        requireConnectionAcquisitionBudget(deadline, hikariConnectionTimeoutMillis);
        try {
            StoredQueryDefinition stored = jdbcTemplate.query(connection -> {
                PreparedStatement statement = connection.prepareStatement(FIND_EXACT_SQL);
                try {
                    // Statement 创建本身可能消耗预算，因此在拿到 Statement 后重新计算剩余整秒数。
                    int timeoutSeconds = queryTimeoutSeconds(deadline);
                    statement.setQueryTimeout(timeoutSeconds);
                    statement.setString(1, datasetId);
                    statement.setString(2, queryId);
                    statement.setString(3, queryVersion);
                    return statement;
                } catch (SQLException | RuntimeException exception) {
                    try {
                        statement.close();
                    } catch (SQLException closeException) {
                        exception.addSuppressed(closeException);
                    }
                    throw exception;
                }
            }, (ResultSetExtractor<StoredQueryDefinition>) rs ->
                    rs.next() ? mapStoredQueryDefinition(rs) : null);
            return Optional.ofNullable(stored);
        } catch (DataAccessException exception) {
            // JDBC Statement 超时可由驱动异常链识别；若连接池等待或其他 JDBC 阶段返回时预算已耗尽，
            // 本次请求同样已经无法在约定时限内完成。预算仍充足的连接池耗尽错误则保留为普通数据访问失败，
            // 不误报为查询执行超时。
            if (isTimeoutException(exception) || deadline.isExpired()) {
                throw new QueryDefinitionLookupTimeoutException(exception);
            }
            throw exception;
        }
    }

    /**
     * Hikari 不能为单次请求动态缩短 connection-timeout，因此准入时预留其完整等待上限，
     * 并额外保留至少一秒给 JDBC Statement。连接提前取得时，未消耗的预算会自然留给 SQL。
     */
    static void requireConnectionAcquisitionBudget(
            QueryExecutionDeadline deadline,
            long connectionTimeoutMillis
    ) {
        Objects.requireNonNull(deadline, "deadline");
        if (connectionTimeoutMillis <= 0) {
            throw new IllegalArgumentException("connectionTimeoutMillis must be positive");
        }
        long connectionWaitNanos = java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(connectionTimeoutMillis);
        long requiredNanos;
        try {
            requiredNanos = Math.addExact(connectionWaitNanos, 1_000_000_000L);
        } catch (ArithmeticException exception) {
            // 配置值极大导致纳秒换算溢出时，按预算永远不足处理，避免溢出后错误放行。
            requiredNanos = Long.MAX_VALUE;
        }
        if (deadline.remainingNanos() <= requiredNanos) {
            throw new QueryDefinitionLookupTimeoutException();
        }
    }

    /**
     * JDBC 查询超时只能按整秒设置；向下取整，绝不通过向上取整扩大本次预算。
     */
    static int queryTimeoutSeconds(QueryExecutionDeadline deadline) {
        long remainingNanos = deadline.remainingNanos();
        if (remainingNanos < 1_000_000_000L) {
            throw new QueryDefinitionLookupTimeoutException();
        }
        return (int) Math.min(Integer.MAX_VALUE, remainingNanos / 1_000_000_000L);
    }

    static boolean isTimeoutException(Throwable failure) {
        Set<Throwable> visited = java.util.Collections.newSetFromMap(new IdentityHashMap<>());
        java.util.ArrayDeque<Throwable> pending = new java.util.ArrayDeque<>();
        pending.add(failure);
        while (!pending.isEmpty()) {
            Throwable current = pending.removeFirst();
            if (!visited.add(current)) {
                continue;
            }
            if (current instanceof SQLTimeoutException || current instanceof QueryTimeoutException) {
                return true;
            }
            if (current.getCause() != null) {
                pending.addLast(current.getCause());
            }
            if (current instanceof SQLException sqlException && sqlException.getNextException() != null) {
                pending.addLast(sqlException.getNextException());
            }
        }
        return false;
    }

    private static StoredQueryDefinition mapStoredQueryDefinition(ResultSet rs) throws SQLException {
        Timestamp registeredAt = rs.getTimestamp("registered_at");
        Timestamp updatedAt = rs.getTimestamp("updated_at");
        Timestamp publishedAt = rs.getTimestamp("published_at");
        Timestamp deprecatedAt = rs.getTimestamp("deprecated_at");
        Timestamp retiredAt = rs.getTimestamp("retired_at");
        return new StoredQueryDefinition(
                rs.getString("dataset_id"),
                rs.getString("query_id"),
                rs.getString("query_version"),
                rs.getString("digest_profile"),
                HexFormat.of().formatHex(rs.getBytes("query_digest")),
                rs.getString("canonical_content"),
                rs.getString("contract_id"),
                rs.getString("contract_version"),
                rs.getString("schema_version"),
                HexFormat.of().formatHex(rs.getBytes("contract_digest")),
                LifecycleStatus.valueOf(rs.getString("status")),
                rs.getLong("state_revision"),
                toLocalDateTime(registeredAt),
                toLocalDateTime(updatedAt),
                toLocalDateTime(publishedAt),
                toLocalDateTime(deprecatedAt),
                toLocalDateTime(retiredAt)
        );
    }

    public static class QueryDefinitionLookupTimeoutException extends RuntimeException {
        public QueryDefinitionLookupTimeoutException() {
            super("Query Definition lookup has insufficient remaining execution budget");
        }

        public QueryDefinitionLookupTimeoutException(Throwable cause) {
            super("Query Definition JDBC lookup exceeded its execution budget", cause);
        }
    }

    /**
     * Advances lifecycle state for one exact immutable version.
     *
     * <p>The row lock serializes competing transitions. The caller's revision is checked while
     * holding that lock, so stale operators cannot overwrite a newer lifecycle decision.</p>
     */
    public StoredQueryDefinition transitionLifecycle(
            String datasetId,
            String queryId,
            String queryVersion,
            LifecycleStatus targetStatus,
            long expectedStateRevision
    ) {
        requireText(datasetId, "datasetId");
        requireText(queryId, "queryId");
        requireText(queryVersion, "queryVersion");
        Objects.requireNonNull(targetStatus, "targetStatus");
        if (expectedStateRevision < 0) {
            throw new IllegalArgumentException("expectedStateRevision must not be negative");
        }

        StoredQueryDefinition updated = transactionTemplate.execute(status -> {
            StoredQueryDefinition current = findExact(LOCK_EXACT_SQL, datasetId, queryId, queryVersion)
                    .orElseThrow(() -> new QueryDefinitionVersionNotFoundException(
                            datasetId, queryId, queryVersion));
            if (current.stateRevision() != expectedStateRevision) {
                throw new LifecycleRevisionConflictException(
                        expectedStateRevision, current.stateRevision());
            }
            if (!isAllowedTransition(current.status(), targetStatus)) {
                throw new InvalidLifecycleTransitionException(current.status(), targetStatus);
            }

            // Only enum-approved column names reach SQL formatting; values remain bound parameters.
            String timestampColumn = switch (targetStatus) {
                case PUBLISHED -> "published_at";
                case DEPRECATED -> "deprecated_at";
                case RETIRED -> "retired_at";
                case DRAFT -> throw new InvalidLifecycleTransitionException(current.status(), targetStatus);
            };
            String updateSql = """
                    UPDATE query_definition_version
                    SET status = ?, state_revision = state_revision + 1,
                        updated_at = UTC_TIMESTAMP(6), %s = UTC_TIMESTAMP(6)
                    WHERE dataset_id = ? AND query_id = ? AND query_version = ?
                    """.formatted(timestampColumn);
            int changed = jdbcTemplate.update(updateSql, targetStatus.name(),
                    datasetId, queryId, queryVersion);
            if (changed != 1) {
                throw new IllegalStateException("Locked Query Definition version was not updated");
            }
            return findExact(FIND_EXACT_SQL, datasetId, queryId, queryVersion)
                    .orElseThrow(() -> new IllegalStateException(
                            "Query Definition version missing after lifecycle transition"));
        });
        if (updated == null) {
            throw new IllegalStateException("Query Definition lifecycle transaction produced no result");
        }
        return updated;
    }

    private static boolean isAllowedTransition(LifecycleStatus current, LifecycleStatus target) {
        return (current == LifecycleStatus.DRAFT && target == LifecycleStatus.PUBLISHED)
                || (current == LifecycleStatus.PUBLISHED && target == LifecycleStatus.DEPRECATED)
                || (current == LifecycleStatus.DEPRECATED && target == LifecycleStatus.RETIRED);
    }

    private Optional<StoredQueryDefinition> findExact(
            String sql,
            String datasetId,
            String queryId,
            String queryVersion
    ) {
        try {
            return Optional.ofNullable(jdbcTemplate.queryForObject(sql,
                    (rs, rowNum) -> mapStoredQueryDefinition(rs), datasetId, queryId, queryVersion));
        } catch (EmptyResultDataAccessException exception) {
            return Optional.empty();
        }
    }

    private static LocalDateTime toLocalDateTime(Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toLocalDateTime();
    }

    private static void requireText(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
    }

    public enum LifecycleStatus {
        DRAFT, PUBLISHED, DEPRECATED, RETIRED
    }

    public record RegistrationResult(boolean created, StoredQueryDefinition definition) {
        public RegistrationResult {
            Objects.requireNonNull(definition, "definition");
        }
    }

    public record StoredQueryDefinition(
            String datasetId,
            String queryId,
            String queryVersion,
            String digestProfile,
            String queryDigest,
            String canonicalContent,
            String contractId,
            String contractVersion,
            String schemaVersion,
            String contractDigest,
            LifecycleStatus status,
            long stateRevision,
            LocalDateTime registeredAt,
            LocalDateTime updatedAt,
            LocalDateTime publishedAt,
            LocalDateTime deprecatedAt,
            LocalDateTime retiredAt
    ) {
    }


    public static class QueryDefinitionVersionNotFoundException extends RuntimeException {
        public QueryDefinitionVersionNotFoundException(String datasetId, String queryId, String queryVersion) {
            super("Query Definition version not found: " + datasetId + "/" + queryId + "/" + queryVersion);
        }
    }

    public static class LifecycleRevisionConflictException extends RuntimeException {
        public LifecycleRevisionConflictException(long expected, long actual) {
            super("Query Definition lifecycle revision conflict: expected " + expected + " but was " + actual);
        }
    }

    public static class InvalidLifecycleTransitionException extends RuntimeException {
        public InvalidLifecycleTransitionException(LifecycleStatus current, LifecycleStatus target) {
            super("Invalid Query Definition lifecycle transition: " + current + " -> " + target);
        }
    }

    public static class QueryDefinitionVersionConflictException extends RuntimeException {
        public QueryDefinitionVersionConflictException(String datasetId, String queryId, String queryVersion) {
            super("Query Definition version already exists with different content: "
                    + datasetId + "/" + queryId + "/" + queryVersion);
        }
    }
}
