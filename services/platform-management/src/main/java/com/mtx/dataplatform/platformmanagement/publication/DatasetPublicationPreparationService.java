package com.mtx.dataplatform.platformmanagement.publication;

import com.mtx.dataplatform.platformmanagement.publication.pointer.PublishedPointer;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Timestamp;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * <pre>
 * Dataset Publication 准备服务
 * 用途：将已通过 Validation 的 Write Intent 原子转换为 PUBLISHING，并建立 PREPARED Dataset Version 与 Publication。
 * 1. 只处理 READY_TO_PUBLISH；选定的 Validation Run、Manifest 和 Pointer 快照必须再次核验。
 * 2. 候选版本、Publication、Intent 状态和审计在同一个 MySQL 事务提交。
 * 3. 版本及 Publication ID 从 Write Intent 确定性派生，使相同 Intent 的并发/重试请求收敛到同一命令身份。
 * 4. Pointer 冲突会将 Intent 终结为 CONFLICTED，不会创建候选版本或 Publication。
 * 5. 本服务只访问 Platform Management 本地控制库，不调用 Task Control、Doris 或其他服务。
 * </pre>
 */
@Service
public class DatasetPublicationPreparationService {

    private final JdbcTemplate jdbcTemplate;
    private final TransactionTemplate transactionTemplate;

    public DatasetPublicationPreparationService(
            JdbcTemplate jdbcTemplate,
            PlatformTransactionManager transactionManager
    ) {
        this.jdbcTemplate = jdbcTemplate;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
    }

    public PreparationResult prepare(String writeIntentId, String actorId) {
        requireText(writeIntentId, "writeIntentId");
        requireText(actorId, "actorId");
        PreparationResult result = transactionTemplate.execute(
                status -> prepareInTransaction(writeIntentId, actorId)
        );
        if (result == null) {
            throw new IllegalStateException("publication preparation transaction produced no result");
        }
        return result;
    }

    private PreparationResult prepareInTransaction(String writeIntentId, String actorId) {
        IntentIdentity identity = findIntentIdentity(writeIntentId);

        // 与最终提交保持一致：先锁 Dataset Pointer，再锁 Write Intent。
        PublishedPointer pointer = lockPointer(identity.datasetId());
        Intent intent = lockIntent(writeIntentId);

        if (!Objects.equals(intent.datasetId(), identity.datasetId())) {
            throw new IllegalStateException("Write Intent dataset identity changed while loading");
        }

        String versionId = stableId("version-", writeIntentId);
        String versionName = "intent-" + stableId("", writeIntentId);
        String publicationId = stableId("publication-", writeIntentId);
        byte[] requestHash = requestHash(intent, versionId, publicationId, actorId);

        ExistingPublication existing = findExistingPublication(writeIntentId);
        if (existing != null) {
            if (!Objects.equals(existing.publicationId(), publicationId)
                    || !Objects.equals(existing.targetVersionId(), versionId)
                    || !MessageDigest.isEqual(existing.requestHash(), requestHash)) {
                throw new IllegalStateException("Write Intent already has a different Publication request");
            }
            return new PreparationResult(
                    writeIntentId, existing.publicationId(), existing.targetVersionId(),
                    existing.datasetVersion(), existing.status(), intent.expectedPointerRevision()
            );
        }

        if (!"READY_TO_PUBLISH".equals(intent.status())) {
            throw new IllegalStateException("Write Intent is not READY_TO_PUBLISH");
        }
        requireCompleteContractIdentity(intent);

        Validation validation = lockSelectedValidation(intent);
        if (!"COMPLETED".equals(validation.runStatus())
                || !"PASSED".equals(validation.result())
                || !Objects.equals(validation.manifestId(), validation.registeredManifestId())
                || !Objects.equals(validation.contractVersion(), intent.contractVersion())
                || !MessageDigest.isEqual(validation.validationDigest(), validation.registeredDigest())
                || validation.memberCount() <= 0
                || validation.memberCount() != validation.actualMemberCount()) {
            throw new IllegalStateException("selected Validation Run does not approve the current Manifest");
        }

        if (pointer.pointerRevision() != intent.expectedPointerRevision()
                || !Objects.equals(pointer.currentDatasetVersionId(), intent.expectedDatasetVersionId())) {
            markIntentConflicted(intent, actorId, writeIntentId);
            return new PreparationResult(
                    writeIntentId, null, null, null, "CONFLICTED", intent.expectedPointerRevision()
            );
        }
        if (pointer.pointerRevision() == Long.MAX_VALUE) {
            throw new IllegalStateException("pointer revision is exhausted");
        }

        jdbcTemplate.update("""
                INSERT INTO dataset_version (
                    dataset_version_id, dataset_id, dataset_version, write_intent_id,
                    manifest_id, manifest_digest, schema_version, contract_id, contract_version,
                    contract_digest, created_at, content_state
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, UTC_TIMESTAMP(6), 'PREPARED')
                """,
                versionId, intent.datasetId(), versionName, writeIntentId,
                validation.manifestId(), validation.registeredDigest(),
                intent.outputSchemaVersion(), intent.contractId(), intent.contractVersion(),
                intent.contractDigest()
        );

        jdbcTemplate.update("""
                INSERT INTO dataset_publication (
                    publication_id, dataset_id, publication_type, write_intent_id,
                    target_dataset_version_id, previous_dataset_version_id,
                    expected_pointer_revision, request_hash, status, state_revision,
                    actor_id, created_at, updated_at
                ) VALUES (?, ?, 'PUBLISH', ?, ?, ?, ?, ?, 'PREPARED', 0,
                          ?, UTC_TIMESTAMP(6), UTC_TIMESTAMP(6))
                """,
                publicationId, intent.datasetId(), writeIntentId, versionId,
                intent.expectedDatasetVersionId(), intent.expectedPointerRevision(),
                requestHash, actorId
        );

        int updated = jdbcTemplate.update("""
                UPDATE dataset_write_intent
                SET status = 'PUBLISHING',
                    state_revision = state_revision + 1,
                    updated_at = UTC_TIMESTAMP(6)
                WHERE write_intent_id = ?
                  AND status = 'READY_TO_PUBLISH'
                  AND state_revision = ?
                """, writeIntentId, intent.stateRevision());
        requireOneRow(updated, "Write Intent READY_TO_PUBLISH -> PUBLISHING");

        insertTransition(
                "WRITE_INTENT", writeIntentId, intent.stateRevision() + 1,
                "READY_TO_PUBLISH", "PUBLISHING", "PUBLISH_PREPARED", actorId, publicationId
        );
        insertTransition(
                "PUBLICATION", publicationId, 0,
                null, "PREPARED", "PUBLISH_PREPARED", actorId, publicationId
        );

        Timestamp createdAt = jdbcTemplate.queryForObject(
                "SELECT created_at FROM dataset_publication WHERE publication_id = ?",
                Timestamp.class, publicationId
        );
        if (createdAt == null) {
            throw new IllegalStateException("prepared Publication has no created_at timestamp");
        }
        return new PreparationResult(
                writeIntentId, publicationId, versionId, versionName,
                "PREPARED", intent.expectedPointerRevision()
        );
    }

    private IntentIdentity findIntentIdentity(String writeIntentId) {
        return jdbcTemplate.query("""
                SELECT dataset_id FROM dataset_write_intent WHERE write_intent_id = ?
                """, (rs, rowNum) -> new IntentIdentity(rs.getString("dataset_id")), writeIntentId)
                .stream().findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Write Intent not found"));
    }

    private PublishedPointer lockPointer(String datasetId) {
        return jdbcTemplate.query("""
                SELECT dataset_id, current_dataset_version_id, current_publication_id,
                       pointer_revision, updated_at
                FROM dataset_published_pointer
                WHERE dataset_id = ?
                FOR UPDATE
                """, (rs, rowNum) -> new PublishedPointer(
                rs.getString("dataset_id"),
                rs.getString("current_dataset_version_id"),
                rs.getString("current_publication_id"),
                rs.getLong("pointer_revision"),
                rs.getTimestamp("updated_at").toLocalDateTime()
        ), datasetId).stream().findFirst()
                .orElseThrow(() -> new IllegalStateException("Published Pointer must be initialized first"));
    }

    private Intent lockIntent(String writeIntentId) {
        return jdbcTemplate.query("""
                SELECT write_intent_id, dataset_id, status, state_revision,
                       expected_pointer_revision, expected_dataset_version_id,
                       selected_validation_run_id, contract_id, contract_version,
                       output_schema_version, contract_digest
                FROM dataset_write_intent
                WHERE write_intent_id = ?
                FOR UPDATE
                """, (rs, rowNum) -> new Intent(
                rs.getString("write_intent_id"),
                rs.getString("dataset_id"),
                rs.getString("status"),
                rs.getLong("state_revision"),
                rs.getLong("expected_pointer_revision"),
                rs.getString("expected_dataset_version_id"),
                rs.getString("selected_validation_run_id"),
                rs.getString("contract_id"),
                rs.getString("contract_version"),
                rs.getString("output_schema_version"),
                rs.getBytes("contract_digest")
        ), writeIntentId).stream().findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Write Intent not found"));
    }

    private Validation lockSelectedValidation(Intent intent) {
        if (intent.selectedValidationRunId() == null) {
            throw new IllegalStateException("Write Intent has no selected Validation Run");
        }
        List<Validation> rows = jdbcTemplate.query("""
                SELECT vr.run_status, vr.result, vr.manifest_id,
                       vr.manifest_digest AS validation_digest, vr.contract_version,
                       manifest.manifest_id AS registered_manifest_id,
                       manifest.manifest_digest AS registered_digest,
                       manifest.member_count
                FROM dataset_validation_run vr
                INNER JOIN dataset_output_manifest manifest
                    ON manifest.write_intent_id = vr.write_intent_id
                   AND manifest.manifest_id = vr.manifest_id
                WHERE vr.validation_run_id = ?
                  AND vr.write_intent_id = ?
                FOR UPDATE
                """, (rs, rowNum) -> new Validation(
                rs.getString("run_status"),
                rs.getString("result"),
                rs.getString("manifest_id"),
                rs.getBytes("validation_digest"),
                rs.getString("contract_version"),
                rs.getString("registered_manifest_id"),
                rs.getBytes("registered_digest"),
                rs.getInt("member_count"),
                0L
        ), intent.selectedValidationRunId(), intent.writeIntentId());

        Validation validation = rows.stream().findFirst()
                .orElseThrow(() -> new IllegalStateException("selected Validation Run or Manifest not found"));
        Long actualCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM dataset_manifest_object WHERE manifest_id = ?",
                Long.class, validation.manifestId()
        );
        return new Validation(
                validation.runStatus(), validation.result(), validation.manifestId(),
                validation.validationDigest(), validation.contractVersion(),
                validation.registeredManifestId(), validation.registeredDigest(),
                validation.memberCount(), actualCount == null ? 0L : actualCount
        );
    }

    private ExistingPublication findExistingPublication(String writeIntentId) {
        return jdbcTemplate.query("""
                SELECT publication.publication_id, publication.target_dataset_version_id,
                       publication.request_hash, publication.status, version.dataset_version
                FROM dataset_publication publication
                INNER JOIN dataset_version version
                    ON version.dataset_version_id = publication.target_dataset_version_id
                WHERE publication.write_intent_id = ?
                FOR UPDATE
                """, (rs, rowNum) -> new ExistingPublication(
                rs.getString("publication_id"),
                rs.getString("target_dataset_version_id"),
                rs.getBytes("request_hash"),
                rs.getString("status"),
                rs.getString("dataset_version")
        ), writeIntentId).stream().findFirst().orElse(null);
    }

    private void markIntentConflicted(Intent intent, String actorId, String commandId) {
        int updated = jdbcTemplate.update("""
                UPDATE dataset_write_intent
                SET status = 'CONFLICTED',
                    state_revision = state_revision + 1,
                    terminal_at = UTC_TIMESTAMP(6),
                    updated_at = UTC_TIMESTAMP(6)
                WHERE write_intent_id = ?
                  AND status = 'READY_TO_PUBLISH'
                  AND state_revision = ?
                """, intent.writeIntentId(), intent.stateRevision());
        requireOneRow(updated, "Write Intent conflict transition");
        insertTransition(
                "WRITE_INTENT", intent.writeIntentId(), intent.stateRevision() + 1,
                "READY_TO_PUBLISH", "CONFLICTED", "POINTER_REVISION_CONFLICT",
                actorId, commandId
        );
    }

    private void insertTransition(
            String aggregateType, String aggregateId, long transitionNo,
            String fromState, String toState, String reasonCode, String actorId, String commandId
    ) {
        jdbcTemplate.update("""
                INSERT INTO dataset_publication_state_transition (
                    transition_id, aggregate_type, aggregate_id, transition_no,
                    from_state, to_state, reason_code, actor_id,
                    correlation_id, command_id, details_ref, occurred_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, NULL, UTC_TIMESTAMP(6))
                """,
                UUID.randomUUID().toString().replace("-", ""),
                aggregateType, aggregateId, transitionNo, fromState, toState,
                reasonCode, actorId, commandId, commandId
        );
    }

    private static byte[] requestHash(
            Intent intent, String versionId, String publicationId, String actorId
    ) {
        String legacyCanonical = String.join("|",
                intent.writeIntentId(), intent.datasetId(), versionId, publicationId,
                Long.toString(intent.expectedPointerRevision()),
                Objects.toString(intent.expectedDatasetVersionId(), ""),
                intent.selectedValidationRunId(), actorId
        );
        // Preserve the pre-V10 hash for historical intents whose contract digest is intentionally NULL.
        String canonical = intent.contractDigest() == null ? legacyCanonical
                : legacyCanonical + "|" + intent.contractId() + "|" + intent.contractVersion()
                + "|" + intent.outputSchemaVersion() + "|" + HexFormat.of().formatHex(intent.contractDigest());
        return sha256(canonical);
    }

    private static void requireCompleteContractIdentity(Intent intent) {
        if (intent.contractId() == null || intent.contractId().isBlank()
                || intent.contractVersion() == null || intent.contractVersion().isBlank()
                || intent.outputSchemaVersion() == null || intent.outputSchemaVersion().isBlank()
                || intent.contractDigest() == null || intent.contractDigest().length != 32) {
            throw new IllegalStateException("Write Intent has an incomplete Dataset Read Contract identity");
        }
    }

    private static String stableId(String prefix, String source) {
        return prefix + HexFormat.of().formatHex(sha256(source)).substring(0, 32);
    }

    private static byte[] sha256(String value) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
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

    public record PreparationResult(
            String writeIntentId,
            String publicationId,
            String datasetVersionId,
            String datasetVersion,
            String status,
            long expectedPointerRevision
    ) {
    }

    private record IntentIdentity(String datasetId) { }

    private record Intent(
            String writeIntentId, String datasetId, String status, long stateRevision,
            long expectedPointerRevision, String expectedDatasetVersionId,
            String selectedValidationRunId, String contractId, String contractVersion,
            String outputSchemaVersion, byte[] contractDigest
    ) { }

    private record Validation(
            String runStatus, String result, String manifestId, byte[] validationDigest,
            String contractVersion, String registeredManifestId, byte[] registeredDigest,
            int memberCount, long actualMemberCount
    ) { }

    private record ExistingPublication(
            String publicationId, String targetVersionId, byte[] requestHash,
            String status, String datasetVersion
    ) { }
}
