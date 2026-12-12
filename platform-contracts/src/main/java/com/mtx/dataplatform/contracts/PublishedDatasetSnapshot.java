package com.mtx.dataplatform.contracts;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Objects;

/**
 * <pre>
 * 已发布 Dataset 读取快照契约
 * 用途：由 Publication Control 向 Data Service 提供一个一致性快照，固定当前 Pointer、Dataset Version 和 Manifest。
 * 1. Data Service 只能按此快照读取物理对象，不得自行选择最新 Task、Attempt 或 Manifest。
 * 2. pointerRevision 与 publicationId 用于诊断读取快照；datasetVersionId/Manifest 身份不可在查询期间替换。
 * 3. 成员列表来自同一 Publication Control MySQL 一致性快照，调用方不得跨版本拼接成员。
 * </pre>
 */
public record PublishedDatasetSnapshot(
        String datasetId,
        String datasetVersionId,
        String datasetVersion,
        String publicationId,
        String publicationType,
        long pointerRevision,
        String manifestId,
        String manifestDigest,
        String manifestSchemaVersion,
        Long claimGeneration,
        String schemaVersion,
        String contractId,
        String contractVersion,
        String contractDigest,
        int memberCount,
        LocalDateTime publishedAt,
        List<Member> members
) {
    public PublishedDatasetSnapshot {
        requireText(datasetId, "datasetId");
        requireText(datasetVersionId, "datasetVersionId");
        requireText(datasetVersion, "datasetVersion");
        requireText(publicationId, "publicationId");
        requireText(publicationType, "publicationType");
        requireText(manifestId, "manifestId");
        requireDigest(manifestDigest, "manifestDigest");
        requireText(manifestSchemaVersion, "manifestSchemaVersion");
        requireText(schemaVersion, "schemaVersion");
        requireText(contractId, "contractId");
        requireText(contractVersion, "contractVersion");
        requireDigest(contractDigest, "contractDigest");
        if (pointerRevision < 1 || memberCount < 1 || (claimGeneration != null && claimGeneration < 1)) {
            throw new IllegalArgumentException("Published dataset snapshot revision/count/generation is invalid");
        }
        Objects.requireNonNull(publishedAt, "publishedAt");
        members = List.copyOf(Objects.requireNonNull(members, "members"));
        if (members.size() != memberCount) {
            throw new IllegalArgumentException("Manifest member count does not match snapshot members");
        }
    }

    public record Member(
            String objectKey,
            String logicalObjectId,
            String objectKind,
            String physicalLocator,
            String physicalObjectVersion,
            String schemaDigest,
            String contentDigest,
            Long rowCount,
            Long byteSize,
            String storageEngine,
            String storageProfileId
    ) {
        public Member(String objectKey, String logicalObjectId, String objectKind, String physicalLocator,
                      String physicalObjectVersion, String schemaDigest, String contentDigest,
                      Long rowCount, Long byteSize) {
            this(objectKey, logicalObjectId, objectKind, physicalLocator, physicalObjectVersion,
                    schemaDigest, contentDigest, rowCount, byteSize, null, null);
        }

        public Member {
            requireText(objectKey, "objectKey");
            requireText(logicalObjectId, "logicalObjectId");
            requireText(objectKind, "objectKind");
            requireText(physicalLocator, "physicalLocator");
            requireText(physicalObjectVersion, "physicalObjectVersion");
            validateStorageRoute(storageEngine, storageProfileId);
            requireDigest(schemaDigest, "schemaDigest");
            if (contentDigest != null) requireDigest(contentDigest, "contentDigest");
            if ((rowCount != null && rowCount < 0) || (byteSize != null && byteSize < 0)) {
                throw new IllegalArgumentException("Manifest member counts and sizes must not be negative");
            }
        }
    }

    private static void validateStorageRoute(String engine, String profileId) {
        if (engine == null && profileId == null) return;
        if (engine == null || !engine.matches("[A-Z][A-Z0-9_]{0,63}"))
            throw new IllegalArgumentException("storageEngine must be a canonical uppercase identifier");
        if (profileId == null || !profileId.matches("[A-Za-z0-9][A-Za-z0-9._:-]{0,127}"))
            throw new IllegalArgumentException("storageProfileId must be a valid profile identifier");
    }

    private static void requireDigest(String value, String name) {
        requireText(value, name);
        if (!value.matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException(name + " must be a lowercase SHA-256 digest");
        }
    }

    private static void requireText(String value, String name) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException(name + " must not be blank");
    }
}
