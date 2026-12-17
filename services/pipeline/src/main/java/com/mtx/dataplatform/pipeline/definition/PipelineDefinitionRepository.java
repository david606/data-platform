package com.mtx.dataplatform.pipeline.definition;

import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Pipeline 定义与版本的 MySQL 持久化边界。
 * 版本分配先锁定 Definition 行，再在同一事务中递增序号并插入快照。
 */
@Repository
public class PipelineDefinitionRepository {
    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;

    public PipelineDefinitionRepository(JdbcTemplate jdbc, PlatformTransactionManager manager) {
        this.jdbc = jdbc;
        this.tx = new TransactionTemplate(manager);
    }

    public Definition createDefinition(String name, String description) {
        String id = UUID.randomUUID().toString();
        return tx.execute(status -> {
            jdbc.update("""
                    INSERT INTO pipeline_definition
                    (pipeline_id, name, description, next_version_number, created_at, updated_at)
                    VALUES (?, ?, ?, 1, UTC_TIMESTAMP(6), UTC_TIMESTAMP(6))
                    """, id, name, description);
            return findDefinition(id).orElseThrow();
        });
    }

    public Definition updateDefinition(String id, String name, String description) {
        return tx.execute(status -> {
            int changed = jdbc.update("""
                    UPDATE pipeline_definition
                    SET name = ?, description = ?, updated_at = UTC_TIMESTAMP(6)
                    WHERE pipeline_id = ?
                    """, name, description, id);
            if (changed == 0) throw new DefinitionNotFoundException(id);
            return findDefinition(id).orElseThrow();
        });
    }

    public Optional<Definition> findDefinition(String id) {
        return jdbc.query("""
                SELECT pipeline_id, name, description, created_at, updated_at
                FROM pipeline_definition WHERE pipeline_id = ?
                """, rs -> rs.next() ? Optional.of(mapDefinition(rs)) : Optional.empty(), id);
    }

    public Version createVersion(String id, String snapshot) {
        byte[] digest = sha256(snapshot.getBytes(StandardCharsets.UTF_8));
        return tx.execute(status -> {
            Long next = jdbc.query("""
                    SELECT next_version_number FROM pipeline_definition
                    WHERE pipeline_id = ? FOR UPDATE
                    """, rs -> rs.next() ? rs.getLong(1) : null, id);
            if (next == null) throw new DefinitionNotFoundException(id);
            String version = "v" + next;
            jdbc.update("""
                    UPDATE pipeline_definition SET next_version_number = ?, updated_at = UTC_TIMESTAMP(6)
                    WHERE pipeline_id = ?
                    """, Math.addExact(next, 1L), id);
            jdbc.update("""
                    INSERT INTO pipeline_definition_version
                    (pipeline_id, pipeline_version, version_number, snapshot, snapshot_digest,
                     status, created_at)
                    VALUES (?, ?, ?, ?, ?, 'DRAFT', UTC_TIMESTAMP(6))
                    """, id, version, next, snapshot, digest);
            return findVersion(id, version).orElseThrow();
        });
    }

    public Optional<Version> findVersion(String id, String version) {
        return jdbc.query("""
                SELECT pipeline_id, pipeline_version, version_number, snapshot, snapshot_digest,
                       status, created_at, published_at, retired_at
                FROM pipeline_definition_version
                WHERE pipeline_id = ? AND pipeline_version = ?
                """, rs -> rs.next() ? Optional.of(mapVersion(rs)) : Optional.empty(), id, version);
    }

    public Version transition(String id, String version, String from, String to) {
        return tx.execute(status -> {
            String timestampColumn = switch (to) {
                case "PUBLISHED" -> "published_at";
                case "RETIRED" -> "retired_at";
                default -> throw new IllegalArgumentException("Unsupported target lifecycle state");
            };
            // 状态目标来自白名单，避免把请求值拼入 SQL 标识符。
            int changed = jdbc.update("""
                    UPDATE pipeline_definition_version
                    SET status = ?, %s = UTC_TIMESTAMP(6)
                    WHERE pipeline_id = ? AND pipeline_version = ? AND status = ?
                    """.formatted(timestampColumn), to, id, version, from);
            if (changed == 0) {
                Version current = findVersion(id, version).orElseThrow(() ->
                        new VersionNotFoundException(id, version));
                throw new InvalidLifecycleTransitionException(current.status(), to);
            }
            return findVersion(id, version).orElseThrow();
        });
    }

    public List<Version> findVersions(String id) {
        return jdbc.query("""
                SELECT pipeline_id, pipeline_version, version_number, snapshot, snapshot_digest,
                       status, created_at, published_at, retired_at
                FROM pipeline_definition_version
                WHERE pipeline_id = ? ORDER BY version_number
                """, (rs, row) -> mapVersion(rs), id);
    }

    private static Definition mapDefinition(ResultSet rs) throws SQLException {
        return new Definition(rs.getString("pipeline_id"), rs.getString("name"),
                rs.getString("description"), rs.getTimestamp("created_at").toInstant(),
                rs.getTimestamp("updated_at").toInstant());
    }

    private static Version mapVersion(ResultSet rs) throws SQLException {
        return new Version(rs.getString("pipeline_id"), rs.getString("pipeline_version"),
                rs.getLong("version_number"), rs.getString("snapshot"),
                HexFormat.of().formatHex(rs.getBytes("snapshot_digest")), rs.getString("status"),
                rs.getTimestamp("created_at").toInstant(),
                rs.getTimestamp("published_at") == null ? null : rs.getTimestamp("published_at").toInstant(),
                rs.getTimestamp("retired_at") == null ? null : rs.getTimestamp("retired_at").toInstant());
    }

    private static byte[] sha256(byte[] value) {
        try { return MessageDigest.getInstance("SHA-256").digest(value); }
        catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }

    public record Definition(String pipelineId, String name, String description,
                             java.time.Instant createdAt, java.time.Instant updatedAt) {}
    public record Version(String pipelineId, String pipelineVersion, long versionNumber, String snapshot,
                          String snapshotDigest, String status, java.time.Instant createdAt,
                          java.time.Instant publishedAt, java.time.Instant retiredAt) {}

    public static class DefinitionNotFoundException extends RuntimeException {
        public DefinitionNotFoundException(String id) { super("Pipeline definition not found: " + id); }
    }
    public static class VersionNotFoundException extends RuntimeException {
        public VersionNotFoundException(String id, String version) { super("Pipeline version not found: " + id + "/" + version); }
    }
    public static class InvalidLifecycleTransitionException extends RuntimeException {
        public InvalidLifecycleTransitionException(String from, String to) {
            super("Invalid pipeline version lifecycle transition: " + from + " -> " + to);
        }
    }
}