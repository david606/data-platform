package com.mtx.dataplatform.platformmanagement.publication.pointer;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.Timestamp;
import java.util.List;
import java.util.Optional;

/**
 * Published Pointer 的持久化入口。只执行初始化和按 Revision 的条件更新，
 * 不编排发布事务，也不调用 Task Control。
 */
@Repository
public class PublishedPointerRepository {

    static final long INITIAL_POINTER_REVISION = 0L;

    private static final String FIND_BY_DATASET_ID_SQL = """
            SELECT
                dataset_id,
                current_dataset_version_id,
                current_publication_id,
                pointer_revision,
                updated_at
            FROM dataset_published_pointer
            WHERE dataset_id = ?
            """;

    /**
     * 与条件更新处在同一事务中的当前读。普通查询在可重复读下可能看到事务开始时的快照，
     * 不能用来解释刚刚失败的更新。
     */
    private static final String LOCK_BY_DATASET_ID_SQL = FIND_BY_DATASET_ID_SQL + " FOR UPDATE";

    private static final String INSERT_INITIAL_SQL = """
            INSERT INTO dataset_published_pointer (
                dataset_id,
                current_dataset_version_id,
                current_publication_id,
                pointer_revision,
                updated_at
            ) VALUES (?, NULL, NULL, ?, UTC_TIMESTAMP(6))
            """;

    /**
     * 条件只包含 Dataset ID 和预期 Revision。影响行数不是 1 时不会再次更新。
     */
    private static final String COMPARE_AND_SET_SQL = """
            UPDATE dataset_published_pointer
            SET current_dataset_version_id = ?,
                current_publication_id = ?,
                pointer_revision = pointer_revision + 1,
                updated_at = UTC_TIMESTAMP(6)
            WHERE dataset_id = ?
              AND pointer_revision = ?
            """;

    private final JdbcTemplate jdbcTemplate;
    private final TransactionTemplate transactionTemplate;

    public PublishedPointerRepository(
            JdbcTemplate jdbcTemplate,
            PlatformTransactionManager transactionManager
    ) {
        this.jdbcTemplate = jdbcTemplate;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
    }

    public Optional<PublishedPointer> findByDatasetId(String datasetId) {
        requireDatasetId(datasetId);
        return query(FIND_BY_DATASET_ID_SQL, datasetId).stream().findFirst();
    }

    /**
     * 为 Dataset 插入 revision 为 0、版本和 Publication 都为空的初始行。
     * 主键冲突时保留已有行，包括已经被 CAS 推进过的行。
     * 并发插入由主键收成一行，不会留下 revision 非 0 的半初始化状态。
     */
    public PointerInitializationResult initialize(String datasetId) {
        requireDatasetId(datasetId);
        PointerInitializationResult.Outcome outcome;
        try {
            jdbcTemplate.update(INSERT_INITIAL_SQL, datasetId, INITIAL_POINTER_REVISION);
            outcome = PointerInitializationResult.Outcome.CREATED;
        } catch (DuplicateKeyException ex) {
            outcome = PointerInitializationResult.Outcome.ALREADY_EXISTS;
        }
        PublishedPointer pointer = findByDatasetId(datasetId)
                .orElseThrow(() -> new IllegalStateException(
                        "pointer row missing after initialization: " + datasetId
                ));
        return new PointerInitializationResult(outcome, pointer);
    }

    /**
     * 仅当当前 Revision 等于预期值时更新指针，并在同一条语句中把 Revision 加 1。
     * 影响 1 行才是成功。影响 0 行时在同一事务里区分“行不存在”和“Revision 冲突”，
     * 然后结束；不会读取新 Revision 后再更新。
     * 这里的事务只覆盖这次条件更新和失败诊断，不包含发布流程的其他写入。
     */
    public PointerCompareAndSetResult compareAndSet(
            String datasetId,
            long expectedRevision,
            String datasetVersionId,
            String publicationId
    ) {
        requireDatasetId(datasetId);
        requireText(datasetVersionId, "datasetVersionId");
        requireText(publicationId, "publicationId");
        if (expectedRevision < INITIAL_POINTER_REVISION) {
            throw new IllegalArgumentException("expectedRevision must not be negative");
        }

        PointerCompareAndSetResult result = transactionTemplate.execute(status -> {
            int updated = jdbcTemplate.update(
                    COMPARE_AND_SET_SQL,
                    datasetVersionId,
                    publicationId,
                    datasetId,
                    expectedRevision
            );
            if (updated == 1) {
                return PointerCompareAndSetResult.applied();
            }
            if (updated != 0) {
                throw new IllegalStateException("CAS update affected unexpected row count: " + updated);
            }
            return lockByDatasetId(datasetId)
                    .map(PointerCompareAndSetResult::conflict)
                    .orElseGet(PointerCompareAndSetResult::notFound);
        });
        if (result == null) {
            throw new IllegalStateException("CAS transaction produced no result");
        }
        return result;
    }

    private Optional<PublishedPointer> lockByDatasetId(String datasetId) {
        return query(LOCK_BY_DATASET_ID_SQL, datasetId).stream().findFirst();
    }

    private List<PublishedPointer> query(String sql, String datasetId) {
        return jdbcTemplate.query(sql, (rs, rowNum) -> {
            Timestamp updatedAt = rs.getTimestamp("updated_at");
            return new PublishedPointer(
                    rs.getString("dataset_id"),
                    rs.getString("current_dataset_version_id"),
                    rs.getString("current_publication_id"),
                    rs.getLong("pointer_revision"),
                    updatedAt.toLocalDateTime()
            );
        }, datasetId);
    }

    private static void requireDatasetId(String datasetId) {
        requireText(datasetId, "datasetId");
    }

    private static void requireText(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
    }
}
