package com.mtx.dataplatform.platformmanagement.publication.pointer;

import com.mtx.dataplatform.contracts.PublishedDatasetSnapshot;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;

/**
 * <pre>
 * Published Dataset Version 解析服务
 * 用途：从 Publication Control 权威库读取 Pointer 当前指向的、已提交且可见的 Dataset Version。
 * 1. Pointer、Publication、Version、Manifest 和成员在同一只读 REPEATABLE READ 快照内读取。
 * 2. 只接受 COMMITTED Publication + AVAILABLE Version，并复核 Pointer 目标、Manifest Digest 和成员数。
 * 3. 不读取 Doris、不返回任意 SQL，也不因缺失/异常状态自动修复 Pointer。
 * 4. Data Service 通过内部 HTTP 契约调用本服务，不得直连 Publication Control 数据库。
 * </pre>
 */
@Service
public class PublishedDatasetVersionResolver {

    private final JdbcTemplate jdbcTemplate;
    private final TransactionTemplate readTransaction;

    public PublishedDatasetVersionResolver(
            JdbcTemplate jdbcTemplate,
            PlatformTransactionManager transactionManager
    ) {
        this.jdbcTemplate = jdbcTemplate;
        this.readTransaction = new TransactionTemplate(transactionManager);
        this.readTransaction.setReadOnly(true);
        this.readTransaction.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
    }

    public PublishedDatasetSnapshot resolve(String datasetId) {
        requireText(datasetId, "datasetId");
        PublishedDatasetSnapshot snapshot = readTransaction.execute(status -> resolveInSnapshot(datasetId));
        return Objects.requireNonNull(snapshot, "Published Dataset read transaction returned no result");
    }

    private PublishedDatasetSnapshot resolveInSnapshot(String datasetId) {
        PointerFacts facts = jdbcTemplate.query("""
                SELECT p.dataset_id, p.current_dataset_version_id, p.current_publication_id,
                       p.pointer_revision,
                       v.dataset_version_id, v.dataset_version, v.manifest_id,
                       v.manifest_digest AS version_manifest_digest, v.schema_version,
                       v.contract_id, v.contract_version, v.contract_digest, v.content_state,
                       publication.publication_type, publication.status AS publication_status,
                       publication.committed_at,
                       manifest.manifest_digest AS registered_manifest_digest,
                       manifest.manifest_schema_version, manifest.claim_generation,
                       manifest.member_count
                FROM dataset_published_pointer p
                LEFT JOIN dataset_version v
                    ON v.dataset_id = p.dataset_id
                   AND v.dataset_version_id = p.current_dataset_version_id
                LEFT JOIN dataset_publication publication
                    ON publication.dataset_id = p.dataset_id
                   AND publication.publication_id = p.current_publication_id
                   AND publication.target_dataset_version_id = p.current_dataset_version_id
                LEFT JOIN dataset_output_manifest manifest
                    ON manifest.write_intent_id = v.write_intent_id
                   AND manifest.manifest_id = v.manifest_id
                WHERE p.dataset_id = ?
                """,
                (rs, rowNum) -> new PointerFacts(
                        rs.getString("dataset_id"),
                        rs.getString("current_dataset_version_id"),
                        rs.getString("current_publication_id"),
                        rs.getLong("pointer_revision"),
                        rs.getString("dataset_version_id"),
                        rs.getString("dataset_version"),
                        rs.getString("manifest_id"),
                        rs.getBytes("version_manifest_digest"),
                        rs.getString("schema_version"),
                        rs.getString("contract_id"),
                        rs.getString("contract_version"),
                        rs.getBytes("contract_digest"),
                        rs.getString("content_state"),
                        rs.getString("publication_type"),
                        rs.getString("publication_status"),
                        rs.getTimestamp("committed_at") == null ? null : rs.getTimestamp("committed_at").toLocalDateTime(),
                        rs.getBytes("registered_manifest_digest"),
                        rs.getString("manifest_schema_version"),
                        rs.getObject("claim_generation") == null ? null : rs.getLong("claim_generation"),
                        rs.getObject("member_count") == null ? null : rs.getInt("member_count")
                ),
                datasetId
        ).stream().findFirst().orElseThrow(() -> new DatasetNotPublishedException(datasetId));

        if (facts.pointerRevision() == 0 || facts.currentDatasetVersionId() == null
                || facts.currentPublicationId() == null) {
            throw new DatasetNotPublishedException(datasetId);
        }
        if (facts.datasetVersionId() == null
                || !facts.currentDatasetVersionId().equals(facts.datasetVersionId())
                || facts.publicationType() == null
                || facts.publicationStatus() == null
                || !"COMMITTED".equals(facts.publicationStatus())
                || !"AVAILABLE".equals(facts.contentState())
                || facts.committedAt() == null
                || facts.contractId() == null
                || facts.contractVersion() == null
                || facts.contractDigest() == null
                || facts.contractDigest().length != 32
                || facts.manifestId() == null
                || facts.registeredManifestDigest() == null
                || facts.versionManifestDigest() == null
                || !MessageDigest.isEqual(facts.versionManifestDigest(), facts.registeredManifestDigest())
                || facts.manifestSchemaVersion() == null
                || facts.memberCount() == null
                || facts.memberCount() < 1) {
            throw new PublishedPointerInvariantViolationException(datasetId);
        }

        List<PublishedDatasetSnapshot.Member> members = jdbcTemplate.query("""
                SELECT object_key, logical_object_id, object_kind, physical_locator,
                       physical_object_version, schema_digest, content_digest, row_count, byte_size,
                       storage_engine, storage_profile_id
                FROM dataset_manifest_object
                WHERE manifest_id = ?
                ORDER BY object_key
                """,
                (rs, rowNum) -> new PublishedDatasetSnapshot.Member(
                        rs.getString("object_key"),
                        rs.getString("logical_object_id"),
                        rs.getString("object_kind"),
                        rs.getString("physical_locator"),
                        rs.getString("physical_object_version"),
                        HexFormat.of().formatHex(rs.getBytes("schema_digest")),
                        rs.getBytes("content_digest") == null ? null
                                : HexFormat.of().formatHex(rs.getBytes("content_digest")),
                        rs.getObject("row_count") == null ? null : rs.getLong("row_count"),
                        rs.getObject("byte_size") == null ? null : rs.getLong("byte_size"),
                        rs.getString("storage_engine"),
                        rs.getString("storage_profile_id")
                ),
                facts.manifestId()
        );
        if (members.size() != facts.memberCount()) {
            throw new PublishedPointerInvariantViolationException(datasetId);
        }

        return new PublishedDatasetSnapshot(
                facts.datasetId(), facts.datasetVersionId(), facts.datasetVersion(),
                facts.currentPublicationId(), facts.publicationType(), facts.pointerRevision(),
                facts.manifestId(), HexFormat.of().formatHex(facts.versionManifestDigest()),
                facts.manifestSchemaVersion(), facts.claimGeneration(),
                facts.schemaVersion(), facts.contractId(), facts.contractVersion(),
                HexFormat.of().formatHex(facts.contractDigest()), facts.memberCount(),
                facts.committedAt(), members
        );
    }

    private static void requireText(String value, String name) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException(name + " must not be blank");
    }

    private record PointerFacts(
            String datasetId, String currentDatasetVersionId, String currentPublicationId, long pointerRevision,
            String datasetVersionId, String datasetVersion, String manifestId, byte[] versionManifestDigest,
            String schemaVersion, String contractId, String contractVersion, byte[] contractDigest, String contentState,
            String publicationType, String publicationStatus, java.time.LocalDateTime committedAt,
            byte[] registeredManifestDigest, String manifestSchemaVersion, Long claimGeneration, Integer memberCount
    ) { }

    public static class DatasetNotPublishedException extends RuntimeException {
        public DatasetNotPublishedException(String datasetId) {
            super("Dataset has no committed Published Version: " + datasetId);
        }
    }

    public static class PublishedPointerInvariantViolationException extends IllegalStateException {
        public PublishedPointerInvariantViolationException(String datasetId) {
            super("Published Pointer does not resolve to a consistent committed Dataset Version: " + datasetId);
        }
    }
}
