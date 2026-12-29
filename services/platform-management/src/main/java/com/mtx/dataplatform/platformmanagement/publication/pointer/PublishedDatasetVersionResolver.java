package com.mtx.dataplatform.platformmanagement.publication.pointer;

import com.mtx.dataplatform.contracts.PublishedDatasetSnapshot;
import com.mtx.dataplatform.contracts.PublishedDatasetVersionIdList;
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

    /**
     * <pre>
     * 按显式 Dataset Version 解析历史已发布版本
     * 用途：解析调用方指定的、已经成功发布的历史 Dataset Version 及其 Manifest 成员。
     * 1. 版本必须属于请求的 Dataset；跨 Dataset 的版本标识按「不存在」处理，不泄露其存在性。
     * 2. 版本必须处于 AVAILABLE，且存在对应的 COMMITTED PUBLISH Publication。
     * 3. Manifest 缺失、摘要不一致或成员数不符时明确失败，绝不回退到当前 Pointer 指向的版本。
     * 4. 不读取也不修改 Published Pointer；pointerRevision 取该版本首次成为当前版本的 Revision。
     * 5. 不改变默认 Pointer 解析行为，本方法只服务显式版本读取。
     * </pre>
     */
    /**
     * 列出该 Dataset 全部已成功发布的 Dataset Version 标识。
     *
     * <p>不返回成员、不读取 Pointer、不读取 Doris。空列表表示尚无 COMMITTED PUBLISH。</p>
     */
    public PublishedDatasetVersionIdList listPublishedVersionIds(String datasetId) {
        requireText(datasetId, "datasetId");
        PublishedDatasetVersionIdList result = readTransaction.execute(
                status -> listPublishedVersionIdsInSnapshot(datasetId));
        return Objects.requireNonNull(result, "Published Dataset version id list returned no result");
    }

    public PublishedDatasetSnapshot resolveVersion(String datasetId, String datasetVersionId) {
        requireText(datasetId, "datasetId");
        requireText(datasetVersionId, "datasetVersionId");
        PublishedDatasetSnapshot snapshot = readTransaction.execute(
                status -> resolveVersionInSnapshot(datasetId, datasetVersionId));
        return Objects.requireNonNull(
                snapshot, "Published Dataset version read transaction returned no result");
    }

    private PublishedDatasetVersionIdList listPublishedVersionIdsInSnapshot(String datasetId) {
        List<String> ids = jdbcTemplate.query("""
                SELECT v.dataset_version_id
                FROM dataset_version v
                INNER JOIN dataset_publication publication
                    ON publication.dataset_id = v.dataset_id
                   AND publication.target_dataset_version_id = v.dataset_version_id
                   AND publication.publication_type = 'PUBLISH'
                   AND publication.status = 'COMMITTED'
                WHERE v.dataset_id = ?
                  AND v.content_state = 'AVAILABLE'
                ORDER BY publication.committed_at DESC, v.dataset_version_id
                """,
                (rs, rowNum) -> rs.getString("dataset_version_id"),
                datasetId);
        return new PublishedDatasetVersionIdList(datasetId, ids);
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

        List<PublishedDatasetSnapshot.Member> members = loadMembers(facts.manifestId());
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

    /**
     * <pre>
     * 在同一只读快照内解析显式指定的历史已发布版本
     * 用途：先确认版本归属，再确认其已成功发布，最后核验 Manifest 与成员完整。
     * 1. 版本行按 (dataset_id, dataset_version_id) 读取；不属于该 Dataset 的版本与不存在的版本同样处理。
     * 2. 发布事实只接受 PUBLISH + COMMITTED 且带有 committed_at 的 Publication。
     * 3. 任何缺失的 Manifest、摘要或成员证据都直接失败，不回退到当前 Pointer。
     * </pre>
     */
    private PublishedDatasetSnapshot resolveVersionInSnapshot(String datasetId, String datasetVersionId) {
        VersionFacts version = jdbcTemplate.query("""
                SELECT dataset_version_id, dataset_id, dataset_version, write_intent_id,
                       manifest_id, manifest_digest, schema_version,
                       contract_id, contract_version, contract_digest, content_state
                FROM dataset_version
                WHERE dataset_id = ?
                  AND dataset_version_id = ?
                """,
                (rs, rowNum) -> new VersionFacts(
                        rs.getString("dataset_version_id"),
                        rs.getString("dataset_id"),
                        rs.getString("dataset_version"),
                        rs.getString("write_intent_id"),
                        rs.getString("manifest_id"),
                        rs.getBytes("manifest_digest"),
                        rs.getString("schema_version"),
                        rs.getString("contract_id"),
                        rs.getString("contract_version"),
                        rs.getBytes("contract_digest"),
                        rs.getString("content_state")
                ),
                datasetId, datasetVersionId
        ).stream().findFirst().orElseThrow(
                () -> new DatasetVersionNotFoundException(datasetId, datasetVersionId));

        if (!"AVAILABLE".equals(version.contentState())) {
            throw new DatasetVersionNotPublishedException(datasetId, datasetVersionId, version.contentState());
        }

        VersionPublicationFacts publication = jdbcTemplate.query("""
                SELECT publication_id, publication_type, status, committed_at,
                       expected_pointer_revision
                FROM dataset_publication
                WHERE dataset_id = ?
                  AND target_dataset_version_id = ?
                  AND publication_type = 'PUBLISH'
                  AND status = 'COMMITTED'
                ORDER BY committed_at DESC, publication_id
                LIMIT 1
                """,
                (rs, rowNum) -> new VersionPublicationFacts(
                        rs.getString("publication_id"),
                        rs.getString("publication_type"),
                        rs.getString("status"),
                        rs.getTimestamp("committed_at") == null
                                ? null : rs.getTimestamp("committed_at").toLocalDateTime(),
                        rs.getLong("expected_pointer_revision")
                ),
                datasetId, datasetVersionId
        ).stream().findFirst().orElseThrow(
                () -> new DatasetVersionNotPublishedException(datasetId, datasetVersionId, "NO_COMMITTED_PUBLICATION"));

        if (publication.committedAt() == null
                || publication.expectedPointerRevision() < 0
                || publication.expectedPointerRevision() == Long.MAX_VALUE) {
            throw new DatasetVersionNotPublishedException(datasetId, datasetVersionId, "NO_COMMITTED_PUBLICATION");
        }

        ManifestFacts manifest = jdbcTemplate.query("""
                SELECT manifest_id, manifest_digest, manifest_schema_version,
                       claim_generation, member_count
                FROM dataset_output_manifest
                WHERE write_intent_id = ?
                  AND manifest_id = ?
                """,
                (rs, rowNum) -> new ManifestFacts(
                        rs.getString("manifest_id"),
                        rs.getBytes("manifest_digest"),
                        rs.getString("manifest_schema_version"),
                        rs.getObject("claim_generation") == null ? null : rs.getLong("claim_generation"),
                        rs.getObject("member_count") == null ? null : rs.getInt("member_count")
                ),
                version.writeIntentId(), version.manifestId()
        ).stream().findFirst().orElseThrow(
                () -> new DatasetVersionManifestException(datasetId, datasetVersionId));

        if (version.contractId() == null || version.contractVersion() == null
                || version.contractDigest() == null || version.contractDigest().length != 32
                || version.manifestId() == null
                || version.manifestDigest() == null
                || manifest.manifestDigest() == null
                || !MessageDigest.isEqual(version.manifestDigest(), manifest.manifestDigest())
                || manifest.manifestSchemaVersion() == null
                || manifest.memberCount() == null
                || manifest.memberCount() < 1) {
            throw new DatasetVersionManifestException(datasetId, datasetVersionId);
        }

        List<PublishedDatasetSnapshot.Member> members = loadMembers(version.manifestId());
        if (members.size() != manifest.memberCount()) {
            throw new DatasetVersionManifestException(datasetId, datasetVersionId);
        }

        // 历史版本成为当前版本时的 Pointer Revision 等于该 Publication 的预期 Revision 加一。
        long pointerRevisionWhenPublished = publication.expectedPointerRevision() + 1;
        return new PublishedDatasetSnapshot(
                version.datasetId(), version.datasetVersionId(), version.datasetVersion(),
                publication.publicationId(), publication.publicationType(), pointerRevisionWhenPublished,
                version.manifestId(), HexFormat.of().formatHex(version.manifestDigest()),
                manifest.manifestSchemaVersion(), manifest.claimGeneration(),
                version.schemaVersion(), version.contractId(), version.contractVersion(),
                HexFormat.of().formatHex(version.contractDigest()), manifest.memberCount(),
                publication.committedAt(), members
        );
    }

    /**
     * 读取一个 Manifest 的全部成员；默认 Pointer 解析与显式版本解析共用同一成员读取语义。
     */
    private List<PublishedDatasetSnapshot.Member> loadMembers(String manifestId) {
        return jdbcTemplate.query("""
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
                manifestId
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

    private record VersionFacts(
            String datasetVersionId, String datasetId, String datasetVersion, String writeIntentId,
            String manifestId, byte[] manifestDigest, String schemaVersion,
            String contractId, String contractVersion, byte[] contractDigest, String contentState
    ) { }

    private record VersionPublicationFacts(
            String publicationId, String publicationType, String status,
            java.time.LocalDateTime committedAt, long expectedPointerRevision
    ) { }

    private record ManifestFacts(
            String manifestId, byte[] manifestDigest, String manifestSchemaVersion,
            Long claimGeneration, Integer memberCount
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

    /**
     * 请求的 Dataset Version 不存在，或不属于该 Dataset。
     * 两种情况合并为同一异常，避免调用方通过错误差异探测其他 Dataset 的版本标识。
     */
    public static class DatasetVersionNotFoundException extends RuntimeException {
        public DatasetVersionNotFoundException(String datasetId, String datasetVersionId) {
            super("Dataset Version does not exist for Dataset " + datasetId + ": " + datasetVersionId);
        }
    }

    /**
     * 版本存在但尚未成功发布：内容未 AVAILABLE，或缺少 COMMITTED PUBLISH Publication。
     * 该异常表示查询被拒绝，调用方不得回退到当前 Published Pointer 版本。
     */
    public static class DatasetVersionNotPublishedException extends RuntimeException {
        public DatasetVersionNotPublishedException(
                String datasetId, String datasetVersionId, String observedState) {
            super("Dataset Version is not a committed published version of Dataset " + datasetId
                    + ": " + datasetVersionId + " (" + observedState + ")");
        }
    }

    /**
     * 已发布版本缺少可用 Manifest 或成员证据，无法安全读取。
     * 该异常表示控制面事实不一致，必须明确失败而不是回退到其他版本。
     */
    public static class DatasetVersionManifestException extends IllegalStateException {
        public DatasetVersionManifestException(String datasetId, String datasetVersionId) {
            super("Dataset Version does not resolve to a consistent Manifest: "
                    + datasetId + "/" + datasetVersionId);
        }
    }
}
