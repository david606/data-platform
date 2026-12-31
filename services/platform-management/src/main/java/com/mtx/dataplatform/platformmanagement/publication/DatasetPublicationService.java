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
    private final MeituanOdsDwdTriggerOutboxWriter meituanOdsDwdTriggerOutboxWriter;
    private final MeituanDwdDimTriggerOutboxWriter meituanDwdDimTriggerOutboxWriter;
    private final MeituanDwsAdsTriggerOutboxWriter meituanDwsAdsTriggerOutboxWriter;

    /**
     * <pre>
     * 构造 Dataset Publication 提交服务
     * 用途：注入控制库访问、事务管理器和 Published Pointer 仓库，确保最终发布使用同一控制库事务。
     * </pre>
     */
    public DatasetPublicationService(
            JdbcTemplate jdbcTemplate,
            PlatformTransactionManager transactionManager,
            PublishedPointerRepository pointerRepository,
            MeituanOdsDwdTriggerOutboxWriter meituanOdsDwdTriggerOutboxWriter,
            MeituanDwdDimTriggerOutboxWriter meituanDwdDimTriggerOutboxWriter,
            MeituanDwsAdsTriggerOutboxWriter meituanDwsAdsTriggerOutboxWriter
    ) {
        this.jdbcTemplate = jdbcTemplate;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
        this.pointerRepository = pointerRepository;
        this.meituanOdsDwdTriggerOutboxWriter = meituanOdsDwdTriggerOutboxWriter;
        this.meituanDwdDimTriggerOutboxWriter = meituanDwdDimTriggerOutboxWriter;
        this.meituanDwsAdsTriggerOutboxWriter = meituanDwsAdsTriggerOutboxWriter;
    }

    /**
     * <pre>
     * 查询 Publication 当前控制面事实
     * 用途：为调用方在请求超时或进程重启后核对真实提交结果，返回 Publication、Intent 与 Pointer 的一致性快照。
     * 该查询只读，不触发发布、不修复状态，也不把 PREPARED 推断为失败。
     * </pre>
     */
    public PublicationStatus getStatus(String publicationId) {
        requireText(publicationId, "publicationId");
        return jdbcTemplate.query("""
                SELECT p.publication_id, p.dataset_id, p.publication_type,
                       p.target_dataset_version_id, p.expected_pointer_revision,
                       p.status AS publication_status, p.state_revision,
                       p.committed_at, p.updated_at,
                       wi.status AS intent_status,
                       pointer.pointer_revision AS current_pointer_revision,
                       pointer.current_dataset_version_id,
                       pointer.current_publication_id
                FROM dataset_publication p
                LEFT JOIN dataset_write_intent wi
                    ON wi.write_intent_id = p.write_intent_id
                LEFT JOIN dataset_published_pointer pointer
                    ON pointer.dataset_id = p.dataset_id
                WHERE p.publication_id = ?
                """,
                (rs, rowNum) -> new PublicationStatus(
                        rs.getString("publication_id"),
                        rs.getString("dataset_id"),
                        rs.getString("publication_type"),
                        rs.getString("target_dataset_version_id"),
                        rs.getLong("expected_pointer_revision"),
                        rs.getString("publication_status"),
                        rs.getLong("state_revision"),
                        rs.getString("intent_status"),
                        rs.getObject("current_pointer_revision") == null
                                ? null : rs.getLong("current_pointer_revision"),
                        rs.getString("current_dataset_version_id"),
                        rs.getString("current_publication_id"),
                        rs.getTimestamp("committed_at") == null
                                ? null : rs.getTimestamp("committed_at").toLocalDateTime(),
                        rs.getTimestamp("updated_at").toLocalDateTime()
                ),
                publicationId
        ).stream().findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Publication not found"));
    }

    /**
     * <pre>
     * 对账 Publication 的控制面持久化事实
     * 用途：只读核对 Publication、Intent、Dataset Version、Validation、Manifest 和 Pointer 的一致性。
     * 该方法只产生诊断分类，不修复状态、不推进 Pointer，也不触发物理写入或发布。
     * </pre>
     */
    public PublicationReconciliation reconcile(String publicationId) {
        requireText(publicationId, "publicationId");
        ReconciliationFacts facts = jdbcTemplate.query("""
                SELECT p.publication_id, p.dataset_id, p.publication_type, p.status AS publication_status,
                       p.target_dataset_version_id, p.previous_dataset_version_id,
                       p.expected_pointer_revision, p.committed_at,
                       wi.status AS intent_status, wi.selected_validation_run_id,
                       wi.expected_dataset_version_id,
                       wi.contract_id AS intent_contract_id,
                       wi.contract_version,
                       wi.output_schema_version AS intent_schema_version,
                       wi.contract_digest AS intent_contract_digest,
                       version.contract_id AS version_contract_id,
                       version.contract_version AS version_contract_version,
                       version.schema_version AS version_schema_version,
                       version.contract_digest AS version_contract_digest,
                       version.content_state AS version_content_state,
                       version.manifest_id AS version_manifest_id,
                       version.manifest_digest AS version_manifest_digest,
                       vr.run_status, vr.result AS validation_result,
                       vr.manifest_id AS validation_manifest_id,
                       vr.manifest_digest AS validation_manifest_digest,
                       vr.contract_version AS validation_contract_version,
                       manifest.manifest_id AS registered_manifest_id,
                       manifest.manifest_digest AS registered_manifest_digest,
                       manifest.member_count,
                       (SELECT COUNT(*) FROM dataset_manifest_object mo
                        WHERE mo.manifest_id = manifest.manifest_id) AS actual_member_count,
                       pointer.pointer_revision AS current_pointer_revision,
                       pointer.current_dataset_version_id,
                       pointer.current_publication_id
                FROM dataset_publication p
                LEFT JOIN dataset_write_intent wi
                    ON wi.write_intent_id = p.write_intent_id
                LEFT JOIN dataset_version version
                    ON version.dataset_id = p.dataset_id
                   AND version.dataset_version_id = p.target_dataset_version_id
                LEFT JOIN dataset_validation_run vr
                    ON vr.write_intent_id = wi.write_intent_id
                   AND vr.validation_run_id = wi.selected_validation_run_id
                LEFT JOIN dataset_output_manifest manifest
                    ON manifest.write_intent_id = wi.write_intent_id
                   AND manifest.manifest_id = version.manifest_id
                LEFT JOIN dataset_published_pointer pointer
                    ON pointer.dataset_id = p.dataset_id
                WHERE p.publication_id = ?
                """, (rs, rowNum) -> new ReconciliationFacts(
                rs.getString("publication_id"), rs.getString("dataset_id"),
                rs.getString("publication_type"), rs.getString("publication_status"),
                rs.getString("target_dataset_version_id"), rs.getString("previous_dataset_version_id"),
                rs.getLong("expected_pointer_revision"),
                rs.getTimestamp("committed_at") == null ? null : rs.getTimestamp("committed_at").toLocalDateTime(),
                rs.getString("intent_status"), rs.getString("selected_validation_run_id"),
                rs.getString("expected_dataset_version_id"),
                rs.getString("intent_contract_id"), rs.getString("contract_version"),
                rs.getString("intent_schema_version"), rs.getBytes("intent_contract_digest"),
                rs.getString("version_contract_id"), rs.getString("version_contract_version"),
                rs.getString("version_schema_version"), rs.getBytes("version_contract_digest"),
                rs.getString("version_content_state"), rs.getString("version_manifest_id"),
                rs.getBytes("version_manifest_digest"), rs.getString("run_status"),
                rs.getString("validation_result"), rs.getString("validation_manifest_id"),
                rs.getBytes("validation_manifest_digest"), rs.getString("validation_contract_version"),
                rs.getString("registered_manifest_id"), rs.getBytes("registered_manifest_digest"),
                rs.getObject("member_count") == null ? null : ((Number) rs.getObject("member_count")).intValue(),
                rs.getObject("actual_member_count") == null ? null : rs.getLong("actual_member_count"),
                rs.getObject("current_pointer_revision") == null ? null : rs.getLong("current_pointer_revision"),
                rs.getString("current_dataset_version_id"), rs.getString("current_publication_id")
        ), publicationId).stream().findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Publication not found"));

        String classification;
        String reason;
        if (!"PUBLISH".equals(facts.publicationType())) {
            classification = "NOT_APPLICABLE";
            reason = "Only PUBLISH Publication reconciliation is supported";
        } else if ("COMMITTED".equals(facts.publicationStatus())) {
            if (facts.committedAt() == null || !"PUBLISHED".equals(facts.intentStatus())
                    || !"AVAILABLE".equals(facts.versionContentState())) {
                classification = "INVARIANT_VIOLATION";
                reason = "COMMITTED Publication is missing committed_at, PUBLISHED Intent, or AVAILABLE Dataset Version";
            } else {
                classification = "ALREADY_COMMITTED";
                reason = "Publication commit is durable; the current Pointer may have advanced later";
            }
        } else if ("PREPARED".equals(facts.publicationStatus())) {
            boolean validationConsistent = facts.selectedValidationRunId() != null
                    && "PUBLISHING".equals(facts.intentStatus())
                    && "PREPARED".equals(facts.versionContentState())
                    && "COMPLETED".equals(facts.validationRunStatus())
                    && "PASSED".equals(facts.validationResult())
                    && facts.versionManifestId() != null
                    && facts.versionManifestId().equals(facts.validationManifestId())
                    && facts.versionManifestId().equals(facts.registeredManifestId())
                    && facts.intentContractId() != null
                    && facts.contractVersion() != null
                    && facts.intentSchemaVersion() != null
                    && facts.intentContractDigest() != null && facts.intentContractDigest().length == 32
                    && Objects.equals(facts.intentContractId(), facts.versionContractId())
                    && Objects.equals(facts.contractVersion(), facts.versionContractVersion())
                    && Objects.equals(facts.intentSchemaVersion(), facts.versionSchemaVersion())
                    && Arrays.equals(facts.intentContractDigest(), facts.versionContractDigest())
                    && facts.contractVersion().equals(facts.validationContractVersion())
                    && facts.versionManifestDigest() != null
                    && Arrays.equals(facts.versionManifestDigest(), facts.validationManifestDigest())
                    && Arrays.equals(facts.versionManifestDigest(), facts.registeredManifestDigest())
                    && facts.memberCount() != null && facts.memberCount() > 0
                    && facts.actualMemberCount() != null
                    && facts.memberCount().longValue() == facts.actualMemberCount();
            if (!validationConsistent) {
                classification = "CONTROL_FACTS_MISMATCH";
                reason = "Intent, Version Contract identity, selected Validation Run, Manifest digest, or Manifest member count is inconsistent";
            } else if (facts.currentPointerRevision() == null) {
                classification = "CONTROL_FACTS_MISMATCH";
                reason = "Published Pointer row is missing";
            } else if (facts.publicationId().equals(facts.currentPublicationId())) {
                classification = "INVARIANT_VIOLATION";
                reason = "PREPARED Publication is already referenced by the Published Pointer";
            } else if (facts.currentPointerRevision() == facts.expectedPointerRevision()
                    && Objects.equals(facts.currentDatasetVersionId(), facts.previousDatasetVersionId())
                    && Objects.equals(facts.currentDatasetVersionId(), facts.expectedDatasetVersionId())) {
                classification = "RECOVERY_BLOCKED";
                reason = "Control-plane facts are consistent, but physical output verification is unavailable";
            } else if (facts.currentPointerRevision() > facts.expectedPointerRevision()
                    && !facts.publicationId().equals(facts.currentPublicationId())) {
                classification = "CONFLICT_CANDIDATE";
                reason = "Published Pointer advanced beyond this Publication expected revision";
            } else {
                classification = "CONTROL_FACTS_MISMATCH";
                reason = "Published Pointer revision or previous Dataset Version differs from the Publication snapshot";
            }
        } else {
            classification = "TERMINAL_STATE";
            reason = "Publication is not PREPARED or COMMITTED; this check never reopens terminal states";
        }

        return new PublicationReconciliation(
                facts.publicationId(), facts.datasetId(), facts.publicationType(), facts.publicationStatus(),
                facts.targetDatasetVersionId(), facts.expectedPointerRevision(), facts.intentStatus(),
                facts.versionContentState(), facts.validationRunStatus(), facts.validationResult(),
                facts.memberCount(), facts.actualMemberCount(), facts.currentPointerRevision(),
                facts.currentDatasetVersionId(), facts.currentPublicationId(), classification, reason
        );
    }

    private record ReconciliationFacts(
            String publicationId, String datasetId, String publicationType, String publicationStatus,
            String targetDatasetVersionId, String previousDatasetVersionId, long expectedPointerRevision,
            LocalDateTime committedAt, String intentStatus, String selectedValidationRunId,
            String expectedDatasetVersionId, String intentContractId, String contractVersion,
            String intentSchemaVersion, byte[] intentContractDigest,
            String versionContractId, String versionContractVersion, String versionSchemaVersion,
            byte[] versionContractDigest, String versionContentState,
            String versionManifestId, byte[] versionManifestDigest, String validationRunStatus,
            String validationResult, String validationManifestId, byte[] validationManifestDigest,
            String validationContractVersion, String registeredManifestId, byte[] registeredManifestDigest,
            Integer memberCount, Long actualMemberCount, Long currentPointerRevision,
            String currentDatasetVersionId, String currentPublicationId
    ) { }

    /**
     * <pre>
     * Publication 对账结果
     * 用途：返回持久化事实和诊断分类；classification 不是业务状态迁移。
     * </pre>
     */
    public record PublicationReconciliation(
            String publicationId, String datasetId, String publicationType, String publicationStatus,
            String targetDatasetVersionId, long expectedPointerRevision, String intentStatus,
            String versionContentState, String validationRunStatus, String validationResult,
            Integer manifestMemberCount, Long actualManifestMemberCount, Long currentPointerRevision,
            String currentDatasetVersionId, String currentPublicationId, String classification, String reason
    ) { }

    /**
     * <pre>
     * Publication 状态核对快照
     * 用途：表达数据库当前持久化的 Publication、Intent 与 Published Pointer 事实，不推断下一步动作。
     * </pre>
     */
    public record PublicationStatus(
            String publicationId,
            String datasetId,
            String publicationType,
            String targetDatasetVersionId,
            long expectedPointerRevision,
            String publicationStatus,
            long stateRevision,
            String intentStatus,
            Long currentPointerRevision,
            String currentDatasetVersionId,
            String currentPublicationId,
            LocalDateTime committedAt,
            LocalDateTime updatedAt
    ) {
    }

    /**
     * <pre>
     * 提交已准备好的 Publication。
     * 用途：执行已准备 Publication 的最终提交，并保证 Pointer、版本、Publication、Intent 与审计在同一事务中原子完成。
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

    /**
     * <pre>
     * 执行 Publication 最终提交事务
     * 用途：验证 PREPARED Publication 的控制面前置条件并原子推进发布状态。
     * 1. 按 Pointer、Intent、Publication、Dataset Version 的固定顺序加锁。
     * 2. 校验 Pointer 预期快照、Intent 身份、目标 Version 和已选 Validation Run。
     * 3. CAS 推进 Pointer，并在同一事务中更新 Version、Publication、Intent 和状态审计。
     * 4. 任一检查或写入失败时整体回滚，不产生部分发布状态。
     * </pre>
     */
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
                || !Objects.equals(version.contractId(), intent.contractId())
                || !Objects.equals(version.contractVersion(), intent.contractVersion())
                || intent.contractId() == null || intent.contractId().isBlank()
                || intent.contractDigest() == null || intent.contractDigest().length != 32
                || !Arrays.equals(version.contractDigest(), intent.contractDigest())) {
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
                "SELECT committed_at FROM dataset_publication WHERE publication_id = ? FOR UPDATE",
                Timestamp.class,
                publicationId
        );
        if (committedAt == null) {
            throw new IllegalStateException("committed Publication has no committed_at timestamp");
        }
        meituanOdsDwdTriggerOutboxWriter.enqueueIfMeituanOrderOds(
                publicationId,
                publication.datasetId(),
                version.datasetVersionId(),
                intent.writeIntentId());
        // DWD → DIM：输入事实就是 DWD 发布登记的 ODS 行引用，DIM 执行器可直接消费。
        meituanDwdDimTriggerOutboxWriter.enqueueIfMeituanOrderDwd(
                publicationId,
                publication.datasetId(),
                version.datasetVersionId(),
                intent.writeIntentId());
        // DWS 与 ODS/DWD 的写入器按 datasetId 互斥：同一个 Publication 只会命中其中一个。
        meituanDwsAdsTriggerOutboxWriter.enqueueIfMeituanOrderDws(
                publicationId,
                publication.datasetId(),
                version.datasetVersionId(),
                intent.writeIntentId());
        return new PublishResult(
                publicationId,
                publication.datasetId(),
                version.datasetVersionId(),
                publication.expectedPointerRevision() + 1,
                committedAt.toLocalDateTime()
        );
    }

    /**
     * <pre>
     * 持久化 Publication Pointer 冲突状态
     * 用途：在最终提交事务回滚后，使用独立事务记录可确认的 Revision 冲突。
     * 1. 使用与最终提交一致的锁顺序，避免与并发发布形成锁顺序反转。
     * 2. 只允许 PREPARED Publication 和 PUBLISHING Intent 转为 CONFLICTED。
     * 3. Publication、Intent 和对应状态审计在同一事务提交。
     * </pre>
     */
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

    /**
     * <pre>
     * 查询 Publication 关联身份
     * 用途：在获取多行锁前读取 Dataset ID 与 Write Intent ID，确定后续固定锁顺序。
     * </pre>
     */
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

    /**
     * <pre>
     * 锁定 Dataset Published Pointer
     * 用途：读取最终提交时的当前 Pointer 快照，并串行化同 Dataset 的发布命令。
     * </pre>
     */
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

    /**
     * <pre>
     * 锁定 Write Intent
     * 用途：读取并保护 Intent 状态、预期 Pointer 快照和已选 Validation Run。
     * </pre>
     */
    private Intent lockIntent(String writeIntentId) {
        return jdbcTemplate.query("""
                SELECT write_intent_id, status, state_revision,
                       expected_pointer_revision, expected_dataset_version_id,
                       selected_validation_run_id, contract_id, contract_version,
                       output_schema_version, contract_digest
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
                        rs.getString("contract_id"),
                        rs.getString("contract_version"),
                        rs.getString("output_schema_version"),
                        rs.getBytes("contract_digest")
                ),
                writeIntentId
        ).stream().findFirst().orElseThrow(
                () -> new IllegalStateException("Write Intent not found")
        );
    }

    /**
     * <pre>
     * 锁定 Publication
     * 用途：读取 Publication 类型、目标版本、预期 Revision 和状态修订号。
     * </pre>
     */
    private Publication lockPublication(String publicationId) {
        return jdbcTemplate.query("""
                SELECT publication_id, dataset_id, publication_type, write_intent_id,
                       target_dataset_version_id, previous_dataset_version_id,
                       expected_pointer_revision, status, state_revision, actor_id, committed_at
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
                        rs.getString("actor_id"),
                        rs.getTimestamp("committed_at") == null
                                ? null
                                : rs.getTimestamp("committed_at").toLocalDateTime()
                ),
                publicationId
        ).stream().findFirst().orElseThrow(
                () -> new IllegalStateException("Publication not found")
        );
    }

    /**
     * <pre>
     * 锁定目标 Dataset Version
     * 用途：确认目标版本属于当前 Dataset 和 Intent，且仍处于 PREPARED。
     * </pre>
     */
    private DatasetVersion lockDatasetVersion(String datasetVersionId) {
        return jdbcTemplate.query("""
                SELECT dataset_version_id, dataset_id, write_intent_id, manifest_id,
                       manifest_digest, schema_version, contract_id, contract_version,
                       contract_digest, content_state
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
                        rs.getString("contract_id"),
                        rs.getString("contract_version"),
                        rs.getBytes("contract_digest"),
                        rs.getString("content_state")
                ),
                datasetVersionId
        ).stream().findFirst().orElseThrow(
                () -> new IllegalStateException("target Dataset Version not found")
        );
    }

    /**
     * <pre>
     * 锁定并核验已选 Validation Run
     * 用途：确保最终提交使用的 Validation 结果对应当前 Intent 和目标 Manifest。
     * 1. Validation 必须 PASSED，Manifest ID 和 Contract Version 必须匹配。
     * 2. Validation 摘要、已注册 Manifest 摘要和 Dataset Version 摘要必须一致。
     * 3. Manifest 声明成员数必须大于零且与实际成员数一致。
     * </pre>
     */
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

    /**
     * <pre>
     * 写入控制面状态迁移审计
     * 用途：记录聚合对象的状态迁移编号、前后状态、原因、操作者和命令关联。
     * </pre>
     */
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

    /**
     * <pre>
     * 构造已提交 Publication 的幂等响应
     * 用途：从已提交记录读取原始 committed_at，返回首次提交时的结果。
     * </pre>
     */
    private PublishResult committedResult(Publication publication) {
        LocalDateTime committedAt = publication.committedAt();
        if (committedAt == null) {
            throw new IllegalStateException("COMMITTED Publication has no committed_at timestamp");
        }
        return new PublishResult(
                publication.publicationId(),
                publication.datasetId(),
                publication.targetDatasetVersionId(),
                publication.expectedPointerRevision() + 1,
                committedAt
        );
    }

    /**
     * <pre>
     * 校验条件状态更新影响行数
     * 用途：要求状态转换恰好更新一行，避免并发条件不满足时继续写入后续审计。
     * </pre>
     */
    private static void requireOneRow(int updated, String operation) {
        if (updated != 1) {
            throw new IllegalStateException(operation + " affected " + updated + " rows");
        }
    }

    /**
     * <pre>
     * 校验必填文本
     * 用途：拒绝空白标识，避免无效主键或状态命令进入持久化流程。
     * </pre>
     */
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
        /**
         * <pre>
         * 构造 Pointer Revision 冲突异常
         * 用途：携带发生并发条件冲突的 Publication ID，供接口层映射为 HTTP 409。
         * </pre>
         */
        public PointerRevisionConflictException(String publicationId) {
            super("Published Pointer revision conflict for Publication " + publicationId);
        }
    }

    /**
     * <pre>
     * Publication 关联身份快照
     * 用途：保存加锁前读取的 Dataset 与 Write Intent 关联键。
     * </pre>
     */
    private record PublicationIdentity(String datasetId, String writeIntentId) {
    }

    /**
     * <pre>
     * Write Intent 提交校验快照
     * 用途：承载最终发布事务需要核对的 Intent 状态、Pointer 预期和契约版本。
     * </pre>
     */
    private record Intent(
            String writeIntentId,
            String status,
            long stateRevision,
            long expectedPointerRevision,
            String expectedDatasetVersionId,
            String selectedValidationRunId,
            String contractId,
            String contractVersion,
            String outputSchemaVersion,
            byte[] contractDigest
    ) {
    }

    /**
     * <pre>
     * Publication 提交校验快照
     * 用途：承载发布类型、目标 Dataset Version、预期 Pointer Revision 和状态修订号。
     * </pre>
     */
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
            String actorId,
            LocalDateTime committedAt
    ) {
    }

    /**
     * <pre>
     * Dataset Version 提交校验快照
     * 用途：承载目标版本与 Manifest、Intent、Schema 和 Contract 的关联信息。
     * </pre>
     */
    private record DatasetVersion(
            String datasetVersionId,
            String datasetId,
            String writeIntentId,
            String manifestId,
            byte[] manifestDigest,
            String schemaVersion,
            String contractId,
            String contractVersion,
            byte[] contractDigest,
            String contentState
    ) {
    }

    /**
     * <pre>
     * Validation Run 提交校验快照
     * 用途：承载 Validation 结果、Manifest 摘要和成员数量核验数据。
     * </pre>
     */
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
