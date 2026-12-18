package com.mtx.dataplatform.platformmanagement.publication.validation;

import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 单次 Validation Run 的不可变规则执行上下文。
 *
 * <p>身份、版本、Manifest 成员和扩展属性必须由 Snapshot Loader 从同一数据库快照加载；
 * 规则实现只消费该上下文，不得重新解析 latest 或覆盖固定快照。</p>
 */
public record ValidationRuleContext(
        String validationRunId,
        String writeIntentId,
        String contractVersion,
        String manifestId,
        String manifestDigest,
        String ruleSetId,
        String ruleSetVersion,
        List<ManifestMember> manifestMembers,
        Map<String, String> attributes
) {
    public ValidationRuleContext {
        requireText(validationRunId, "validationRunId");
        requireText(writeIntentId, "writeIntentId");
        requireText(contractVersion, "contractVersion");
        requireText(manifestId, "manifestId");
        requireText(manifestDigest, "manifestDigest");
        requireText(ruleSetId, "ruleSetId");
        requireText(ruleSetVersion, "ruleSetVersion");
        if (!manifestDigest.matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException("manifestDigest must be a lowercase SHA-256 hex value");
        }
        manifestMembers = List.copyOf(Objects.requireNonNull(manifestMembers, "manifestMembers"));
        if (manifestMembers.isEmpty()) {
            throw new IllegalArgumentException("manifestMembers must not be empty");
        }
        attributes = Map.copyOf(Objects.requireNonNull(attributes, "attributes"));
        attributes.forEach((key, value) -> {
            requireText(key, "attribute key");
            Objects.requireNonNull(value, "attribute value");
        });
    }

    public record ManifestMember(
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
        public ManifestMember {
            requireText(objectKey, "objectKey");
            requireText(logicalObjectId, "logicalObjectId");
            requireText(objectKind, "objectKind");
            requireText(physicalLocator, "physicalLocator");
            requireText(physicalObjectVersion, "physicalObjectVersion");
            requireDigest(schemaDigest, "schemaDigest");
            if (contentDigest != null) {
                requireDigest(contentDigest, "contentDigest");
            }
            if (rowCount != null && rowCount < 0 || byteSize != null && byteSize < 0) {
                throw new IllegalArgumentException("Manifest member counts and sizes must not be negative");
            }
            if ((storageEngine == null) != (storageProfileId == null)) {
                throw new IllegalArgumentException(
                        "storageEngine and storageProfileId must both be present or both absent");
            }
            if (storageEngine != null) {
                requireText(storageEngine, "storageEngine");
                requireText(storageProfileId, "storageProfileId");
            }
        }
    }

    private static void requireDigest(String value, String name) {
        requireText(value, name);
        if (!value.matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException(name + " must be a lowercase SHA-256 hex value");
        }
    }

    private static void requireText(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
    }
}
