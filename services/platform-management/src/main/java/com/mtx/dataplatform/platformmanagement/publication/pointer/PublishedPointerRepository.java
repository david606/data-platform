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
 * <pre>
 * Published Pointer 持久化仓库
 * 用途：提供 Pointer 初始化、读取、行锁读取和 Revision 条件更新能力。
 * 1. 仓库只封装单表持久化操作，不编排完整 Publication 事务。
 * 2. CAS 只在 Dataset ID 与预期 Revision 同时匹配时推进 Pointer。
 * 3. 不调用 Task Control，不在此处变更 Publication 或 Dataset Version 状态。
 * </pre>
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
     * <pre>
     * Pointer 行锁查询 SQL
     * 用途：在条件更新事务中读取当前 Pointer，确保冲突诊断基于当前读而非事务旧快照。
     * </pre>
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
     * <pre>
     * Pointer Revision CAS 更新 SQL
     * 用途：仅当 Dataset ID 和预期 Revision 匹配时推进版本指针并递增 Revision。
     * 影响行数不是 1 时不得自动读取新 Revision 后重试更新。
     * </pre>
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

    /**
     * <pre>
     * 构造 Published Pointer 仓库
     * 用途：注入 JDBC 和事务管理器，提供独立的 Pointer 单表持久化边界。
     * </pre>
     */
    public PublishedPointerRepository(
            JdbcTemplate jdbcTemplate,
            PlatformTransactionManager transactionManager
    ) {
        this.jdbcTemplate = jdbcTemplate;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
    }

    /**
     * <pre>
     * 按 Dataset ID 查询 Published Pointer
     * 用途：读取当前已发布版本指针，不锁定行且不修改状态。
     * </pre>
     */
    public Optional<PublishedPointer> findByDatasetId(String datasetId) {
        requireDatasetId(datasetId);
        return query(FIND_BY_DATASET_ID_SQL, datasetId).stream().findFirst();
    }

    /**
     * <pre>
     * 初始化 Dataset Published Pointer。
     * 用途：插入 revision 为 0 的初始 Pointer；遇到主键冲突时保留原行及其当前发布状态。
     * 1. 初始 Revision 为 0，当前 Dataset Version 与 Publication 均为空。
     * 2. 主键冲突时保留已有行，包括已经被 CAS 推进过的行。
     * 3. 并发初始化最终收敛为一行，不覆盖已存在的发布状态。
     * </pre>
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
     * <pre>
     * 按预期 Revision 更新 Published Pointer。
     * 用途：执行单条 Revision CAS；失败后只返回当前读诊断，不自动刷新 Revision 重试。
     * 1. 仅当当前 Revision 等于 expectedRevision 时更新指针，并在同一条 SQL 中递增 Revision。
     * 2. 影响 1 行表示成功；影响 0 行时在同一事务中区分 Pointer 不存在和 Revision 冲突。
     * 3. 冲突后只返回诊断结果，不读取新 Revision 再次更新。
     * 4. 本方法事务只覆盖 CAS 与失败诊断，不包含 Publication 完整提交流程。
     * </pre>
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

    /**
     * <pre>
     * 在当前事务中锁定读取 Pointer
     * 用途：使用 SELECT FOR UPDATE 获取 Dataset Pointer 当前行，供 CAS 冲突诊断使用。
     * </pre>
     */
    private Optional<PublishedPointer> lockByDatasetId(String datasetId) {
        return query(LOCK_BY_DATASET_ID_SQL, datasetId).stream().findFirst();
    }

    /**
     * <pre>
     * 执行 Pointer 查询并映射结果
     * 用途：将查询结果映射为 PublishedPointer 快照，供普通读取和锁定读取共用。
     * </pre>
     */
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

    /**
     * <pre>
     * 校验 Dataset ID
     * 用途：复用统一文本校验，拒绝空白 Dataset 标识。
     * </pre>
     */
    private static void requireDatasetId(String datasetId) {
        requireText(datasetId, "datasetId");
    }

    /**
     * <pre>
     * 校验必填文本
     * 用途：拒绝空白字段，避免无效标识进入 Pointer 查询或更新。
     * </pre>
     */
    private static void requireText(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
    }
}
