package com.mtx.dataplatform.platformmanagement.publication;

import com.mtx.dataplatform.platformmanagement.publication.pointer.PointerCompareAndSetResult;
import com.mtx.dataplatform.platformmanagement.publication.pointer.PublishedPointer;
import com.mtx.dataplatform.platformmanagement.publication.pointer.PublishedPointerRepository;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * <pre>
 * Dataset Publication 最终提交服务
 * 用途：在 Publication Control 本地事务中完成 Publication 提交和 Published Pointer 原子推进。
 * 1. 本服务只处理已进入 PREPARED 的 Publication；Manifest、物理对象和 Validation 必须预先完成。
 * 2. Task Control Accepted Result 凭证必须在创建 PREPARED Publication 前核验并本地登记。
 * 3. 最终提交事务只读取本地控制面记录，不在事务内调用远程服务。
 * 4. Pointer、Dataset Version、Publication、Write Intent 和状态审计必须原子提交。
 * 5. 本服务不负责跨 Dataset 全局原子发布。
 * </pre>
 */
@Service
public class DatasetPublicationService {

    private final JdbcTemplate jdbcTemplate;
    private final TransactionTemplate transactionTemplate;
    private final PublishedPointerRepository pointerRepository;

    public DatasetPublicationService(
            JdbcTemplate jdbcTemplate,
            PlatformTransactionManager transactionManager,
            PublishedPointerRepository pointerRepository
    ) {
        this.jdbcTemplate = jdbcTemplate;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
        this.pointerRepository = pointerRepository;
    }

    /**
     * <pre>
     * 提交已准备好的 Publication。
 * 用途：说明该功能的职责及其关键约束。
     * 1. 同一个 publicationId 重复提交时返回原 COMMITTED 事实。
     * 2. Pointer Revision 冲突先回滚发布事务，再用独立短事务记录 CONFLICTED。
     * 3. Pointer 与 Publication 等控制面状态在同一事务提交，失败时整体回滚。
     * </pre>
     */
    public PublishResult publish(String publicationId) {
        requireText(publicationId, "publicationId");
        try {
            PublishResult result = transactionTemplate.execute(
                    status -> publishInTransaction(publicationId)
            );
            if (result == null) {
                throw new IllegalStateException("publication transaction produced no result");
            }
            return result;
        } catch (PointerRevisionConflictException conflict) {
            markConflicted(publicationId);
            throw conflict;
        }
    }

    private PublishResult publishInTransaction(String publicationId) {
        PublicationIdentity identity = findPublicationIdentity(publicationId);
        if (identity.writeIntentId() == null) {
            throw new IllegalArgumentException("publication is not a PUBLISH operation");
        }

        // 固定锁顺序：Pointer -> Intent -> Publication -> Dataset Version。
        PublishedPointer pointer = lockPointer(identity.datasetId());
        Intent intent = lockIntent(identity.writeIntentId());
        Publication publication = lockPublication(publicationId);

        if ("COMMITTED".equals(publication.status())) {
            return committedResult(publication);
        }
        if (!"PUBLISH".equals(publication.type()) || !"PREPARED".equals(publication.status())) {
            throw new IllegalStateException("publication is not a prepared PUBLISH");
        }
        if (!Objects.equals(publication.datasetId(), identity.datasetId())
                || !Objects.equals(publication.writeIntentId(), identity.writeIntentId())) {
            throw new IllegalStateException("publication identity changed while loading");
        }
        if (!"PUBLISHING".equals(intent.status())) {
            throw new IllegalStateException("write intent is not PUBLISHING");
        }

        if (pointer.pointerRevision() != publication.expectedPointerRevision()
                || pointer.pointerRevision() != intent.expectedPointerRevision()
                || !Objects.equals(pointer.currentDatasetVersionId(), intent.expectedDatasetVersionId())
                || !Objects.equals(publication.previousDatasetVersionId(), intent.expectedDatasetVersionId())) {
            throw new PointerRevisionConflictException(publicationId);
        }
        if (publication.expectedPointerRevision() == Long.MAX_VALUE) {
            throw new IllegalStateException("pointer revision is exhausted");
        }

        DatasetVersion version = lockDatasetVersion(publication.targetDatasetVersionId());
        if (!Objects.equals(version.datasetId(), publication.datasetId())
                || !Objects.equals(version.writeIntentId(), intent.writeIntentId())
                || !Objects.equals(version.datasetVersionId(), publication.targetDatasetVersionId())
                || !"PREPARED".equals(version.contentState())
                || !Objects.equals(version.schemaVersion(), intent.outputSchemaVersion())
                || !Objects.equals(version.contractVersion(), intent.contractVersion())) {
            throw new IllegalStateException("target Dataset Version does not match the prepared Intent");
        }

        Validation validation = lockSelectedValidation(intent);
        if (!"PASSED".equals(validation.result())
                || !Objects.equals(validation.manifestId(), version.manifestId())
                || !Objects.equals(validation.contractVersion(), intent.contractVersion())
                || !Arrays.equals(validation.validationManifestDigest(), validation.registeredManifestDigest())
                || !Arrays.equals(validation.validationManifestDigest(), version.manifestDigest())
                || validation.declaredMemberCount() <= 0
                || validation.declaredMemberCount() != validation.actualMemberCount()) {
            throw new IllegalStateException("selected Validation Run does not approve the target Manifest");
        }

        PointerCompareAndSetResult cas = pointerRepository.compareAndSet(
                publication.datasetId(),
                publication.expectedPointerRevision(),
                version.datasetVersionId(),
                publication.publicationId()
        );
        if (cas.outcome() != PointerCompareAndSetResult.Outcome.APPLIED) {
            throw new PointerRevisionConflictException(publicationId);
        }

        int versionUpdated = jdbcTemplate.update("""
                UPDATE dataset_version
                SET content_state = 'AVAILABLE'
                WHERE dataset_id = ?
                  AND dataset_version_id = ?
                  AND write_intent_id = ?
                  AND content_state = 'PREPARED'
                """,
                publication.datasetId(), version.datasetVersionId(), intent.writeIntentId());
        requireOneRow(versionUpdated, "Dataset Version transition");

        int publicationUpdated = jdbcTemplate.update("""
                UPDATE dataset_publication
                SET status = 'COMMITTED',
                    state_revision = state_revision + 1,
                    committed_at = UTC_TIMESTAMP(6),
                    updated_at = UTC_TIMESTAMP(6)
                WHERE publication_id = ?
                  AND status = 'PREPARED'
                  AND state_revision = ?
                """, publicationId, publication.stateRevision());
        requireOneRow(publicationUpdated, "Publication transition");

        int intentUpdated = jdbcTemplate.update("""
                UPDATE dataset_write_intent
                SET status = 'PUBLISHED',
                    state_revision = state_revision + 1,
                    terminal_at = UTC_TIMESTAMP(6),
                    updated_at = UTC_TIMESTAMP(6)
                WHERE write_intent_id = ?
                  AND status = 'PUBLISHING'
                  AND state_revision = ?
                """, intent.writeIntentId(), intent.stateRevision());
        requireOneRow(intentUpdated, "Write Intent transition");

        insertTransition(
                "PUBLICATION", publicationId, publication.stateRevision() + 1,
                "PREPARED", "COMMITTED", "PUBLISH_COMMITTED",
                publication.actorId(), publicationId
        );
        insertTransition(
                "WRITE_INTENT", intent.writeIntentId(), intent.stateRevision() + 1,
                "PUBLISHING", "PUBLISHED", "PUBLISH_COMMITTED",
                publication.actorId(), publicationId
        );
        insertTransition(
                "POINTER", publication.datasetId(), publication.expectedPointerRevision() + 1,
                pointer.currentDatasetVersionId() == null ? "UNPUBLISHED" : "PUBLISHED",
                "PUBLISHED", "PUBLISH_COMMITTED", publication.actorId(), publicationId
        );

        Timestamp committedAt = jdbcTemplate.queryForObject(
                "SELECT committed_at FROM dataset_publication WHERE publication_id = ?",
                Timestamp.class,
                publicationId
        );
        if (committedAt == null) {
            throw new IllegalStateException("committed Publication has no committed_at timestamp");
        }
        return new PublishResult(
                publicationId,
                publication.datasetId(),
                version.datasetVersionId(),
                publication.expectedPointerRevision() + 1,
                committedAt.toLocalDateTime()
        );
    }

    private void markConflicted(String publicationId) {
        transactionTemplate.executeWithoutResult(status -> {
            PublicationIdentity identity = findPublicationIdentity(publicationId);
            if (identity.writeIntentId() == null) {
                throw new IllegalArgumentException("publication is not a PUBLISH operation");
            }
            lockPointer(identity.datasetId());
            Intent intent = lockIntent(identity.writeIntentId());
            Publication publication = lockPublication(publicationId);

            if ("COMMITTED".equals(publication.status()) || "CONFLICTED".equals(publication.status())) {
                return;
            }
            if (!"PREPARED".equals(publication.status()) || !"PUBLISHING".equals(intent.status())) {
                throw new IllegalStateException("cannot mark this Publication as CONFLICTED");
            }

            int publicationUpdated = jdbcTemplate.update("""
                    UPDATE dataset_publication
                    SET status = 'CONFLICTED',
                        reason_code = 'POINTER_REVISION_CONFLICT',
                        state_revision = state_revision + 1,
                        updated_at = UTC_TIMESTAMP(6)
                    WHERE publication_id = ?
                      AND status = 'PREPARED'
                      AND state_revision = ?
                    """, publicationId, publication.stateRevision());
            requireOneRow(publicationUpdated, "Publication conflict transition");

            int intentUpdated = jdbcTemplate.update("""
                    UPDATE dataset_write_intent
                    SET status = 'CONFLICTED',
                        state_revision = state_revision + 1,
                        terminal_at = UTC_TIMESTAMP(6),
                        updated_at = UTC_TIMESTAMP(6)
                    WHERE write_intent_id = ?
                      AND status = 'PUBLISHING'
                      AND state_revision = ?
                    """, intent.writeIntentId(), intent.stateRevision());
            requireOneRow(intentUpdated, "Write Intent conflict transition");

            insertTransition(
                    "PUBLICATION", publicationId, publication.stateRevision() + 1,
                    "PREPARED", "CONFLICTED", "POINTER_REVISION_CONFLICT",
                    publication.actorId(), publicationId
            );
            insertTransition(
                    "WRITE_INTENT", intent.writeIntentId(), intent.stateRevision() + 1,
                    "PUBLISHING", "CONFLICTED", "POINTER_REVISION_CONFLICT",
                    publication.actorId(), publicationId
            );
        });
    }

    private PublicationIdentity findPublicationIdentity(String publicationId) {
        List<PublicationIdentity> rows = jdbcTemplate.query("""
                SELECT dataset_id, write_intent_id
                FROM dataset_publication
                WHERE publication_id = ?
                """,
                (rs, rowNum) -> new PublicationIdentity(
                        rs.getString("dataset_id"),
                        rs.getString("write_intent_id")
                ),
                publicationId
        );
        return rows.stream().findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Publication not found"));
    }

    private PublishedPointer lockPointer(String datasetId) {
        List<PublishedPointer> rows = jdbcTemplate.query("""
                SELECT dataset_id, current_dataset_version_id, current_publication_id,
                       pointer_revision, updated_at
                FROM dataset_published_pointer
                WHERE dataset_id = ?
                FOR UPDATE
                """,
                (rs, rowNum) -> new PublishedPointer(
                        rs.getString("dataset_id"),
                        rs.getString("current_dataset_version_id"),
                        rs.getString("current_publication_id"),
                        rs.getLong("pointer_revision"),
                        rs.getTimestamp("updated_at").toLocalDateTime()
                ),
                datasetId
        );
        return rows.stream().findFirst()
                .orElseThrow(() -> new IllegalStateException("Published Pointer must be initialized first"));
    }

    private Intent lockIntent(String writeIntentId) {
        return jdbcTemplate.query("""
                SELECT write_intent_id, status, state_revision,
                       expected_pointer_revision, expected_dataset_version_id,
                       selected_validation_run_id, contract_version, output_schema_version
                FROM dataset_write_intent
                WHERE write_intent_id = ?
                FOR UPDATE
                """,
                (rs, rowNum) -> new Intent(
                        rs.getString("write_intent_id"),
                        rs.getString("status"),
                        rs.getLong("state_revision"),
                        rs.getLong("expected_pointer_revision"),
                        rs.getString("expected_dataset_version_id"),
                        rs.getString("selected_validation_run_id"),
                        rs.getString("contract_version"),
                        rs.getString("output_schema_version")
                ),
                writeIntentId
        ).stream().findFirst().orElseThrow(
                () -> new IllegalStateException("Write Intent not found")
        );
    }

    private Publication lockPublication(String publicationId) {
        return jdbcTemplate.query("""
                SELECT publication_id, dataset_id, publication_type, write_intent_id,
                       target_dataset_version_id, previous_dataset_version_id,
                       expected_pointer_revision, status, state_revision, actor_id
                FROM dataset_publication
                WHERE publication_id = ?
                FOR UPDATE
                """,
                (rs, rowNum) -> new Publication(
                        rs.getString("publication_id"),
                        rs.getString("dataset_id"),
                        rs.getString("publication_type"),
                        rs.getString("write_intent_id"),
                        rs.getString("target_dataset_version_id"),
                        rs.getString("previous_dataset_version_id"),
                        rs.getLong("expected_pointer_revision"),
                        rs.getString("status"),
                        rs.getLong("state_revision"),
                        rs.getString("actor_id")
                ),
                publicationId
        ).stream().findFirst().orElseThrow(
                () -> new IllegalStateException("Publication not found")
        );
    }

    private DatasetVersion lockDatasetVersion(String datasetVersionId) {
        return jdbcTemplate.query("""
                SELECT dataset_version_id, dataset_id, write_intent_id, manifest_id,
                       manifest_digest, schema_version, contract_version, content_state
                FROM dataset_version
                WHERE dataset_version_id = ?
                FOR UPDATE
                """,
                (rs, rowNum) -> new DatasetVersion(
                        rs.getString("dataset_version_id"),
                        rs.getString("dataset_id"),
                        rs.getString("write_intent_id"),
                        rs.getString("manifest_id"),
                        rs.getBytes("manifest_digest"),
                        rs.getString("schema_version"),
                        rs.getString("contract_version"),
                        rs.getString("content_state")
                ),
                datasetVersionId
        ).stream().findFirst().orElseThrow(
                () -> new IllegalStateException("target Dataset Version not found")
        );
    }

    private Validation lockSelectedValidation(Intent intent) {
        if (intent.selectedValidationRunId() == null) {
            throw new IllegalStateException("Write Intent has no selected Validation Run");
        }
        return jdbcTemplate.query("""
                SELECT vr.validation_run_id, vr.result, vr.manifest_id,
                       vr.manifest_digest AS validation_manifest_digest,
                       vr.contract_version, manifest.manifest_digest AS registered_manifest_digest,
                       manifest.member_count,
                       (SELECT COUNT(*) FROM dataset_manifest_object object
                        WHERE object.manifest_id = manifest.manifest_id) AS actual_member_count
                FROM dataset_validation_run vr
                INNER JOIN dataset_output_manifest manifest
                    ON manifest.write_intent_id = vr.write_intent_id
                   AND manifest.manifest_id = vr.manifest_id
                WHERE vr.validation_run_id = ?
                  AND vr.write_intent_id = ?
                FOR UPDATE
                """,
                (rs, rowNum) -> new Validation(
                        rs.getString("validation_run_id"),
                        rs.getString("result"),
                        rs.getString("manifest_id"),
                        rs.getBytes("validation_manifest_digest"),
                        rs.getString("contract_version"),
                        rs.getBytes("registered_manifest_digest"),
                        rs.getInt("member_count"),
                        rs.getLong("actual_member_count")
                ),
                intent.selectedValidationRunId(),
                intent.writeIntentId()
        ).stream().findFirst().orElseThrow(
                () -> new IllegalStateException("selected Validation Run or Manifest not found")
        );
    }

    private void insertTransition(
            String aggregateType,
            String aggregateId,
            long transitionNo,
            String fromState,
            String toState,
            String reasonCode,
            String actorId,
            String commandId
    ) {
        jdbcTemplate.update("""
                INSERT INTO dataset_publication_state_transition (
                    transition_id, aggregate_type, aggregate_id, transition_no,
                    from_state, to_state, reason_code, actor_id,
                    correlation_id, command_id, details_ref, occurred_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, NULL, UTC_TIMESTAMP(6))
                """,
                UUID.randomUUID().toString(),
                aggregateType,
                aggregateId,
                transitionNo,
                fromState,
                toState,
                reasonCode,
                actorId,
                commandId,
                commandId
        );
    }

    private PublishResult committedResult(Publication publication) {
        Timestamp committedAt = jdbcTemplate.queryForObject(
                "SELECT committed_at FROM dataset_publication WHERE publication_id = ?",
                Timestamp.class,
                publication.publicationId()
        );
        if (committedAt == null) {
            throw new IllegalStateException("COMMITTED Publication has no committed_at timestamp");
        }
        return new PublishResult(
                publication.publicationId(),
                publication.datasetId(),
                publication.targetDatasetVersionId(),
                publication.expectedPointerRevision() + 1,
                committedAt.toLocalDateTime()
        );
    }

    private static void requireOneRow(int updated, String operation) {
        if (updated != 1) {
            throw new IllegalStateException(operation + " affected " + updated + " rows");
        }
    }

    private static void requireText(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
    }

    /**
     * <pre>
     * Publication 最终提交结果
     * 用途：返回已提交 Publication 对应的 Dataset Version、Pointer Revision 和提交时间。
     * </pre>
     */
    public record PublishResult(
            String publicationId,
            String datasetId,
            String datasetVersionId,
            long pointerRevision,
            LocalDateTime committedAt
    ) {
    }

    /**
     * <pre>
     * Published Pointer Revision 冲突异常
     * 用途：表示提交时 Pointer 已不处于 Intent 记录的预期 Revision。
     * 调用方不得自动使用新 Revision 重试原发布命令。
     * </pre>
     */
    public static final class PointerRevisionConflictException extends RuntimeException {
        public PointerRevisionConflictException(String publicationId) {
            super("Published Pointer revision conflict for Publication " + publicationId);
        }
    }

    private record PublicationIdentity(String datasetId, String writeIntentId) {
    }

    private record Intent(
            String writeIntentId,
            String status,
            long stateRevision,
            long expectedPointerRevision,
            String expectedDatasetVersionId,
            String selectedValidationRunId,
            String contractVersion,
            String outputSchemaVersion
    ) {
    }

    private record Publication(
            String publicationId,
            String datasetId,
            String type,
            String writeIntentId,
            String targetDatasetVersionId,
            String previousDatasetVersionId,
            long expectedPointerRevision,
            String status,
            long stateRevision,
            String actorId
    ) {
    }

    private record DatasetVersion(
            String datasetVersionId,
            String datasetId,
            String writeIntentId,
            String manifestId,
            byte[] manifestDigest,
            String schemaVersion,
            String contractVersion,
            String contentState
    ) {
    }

    private record Validation(
            String validationRunId,
            String result,
            String manifestId,
            byte[] validationManifestDigest,
            String contractVersion,
            byte[] registeredManifestDigest,
            int declaredMemberCount,
            long actualMemberCount
    ) {
    }
}
