package com.mtx.dataplatform.dataservice.publication;

import com.mtx.dataplatform.contracts.DatasetReadContract;
import com.mtx.dataplatform.contracts.DatasetReadContractIdentity;
import com.mtx.dataplatform.contracts.LogicalObjectDefinition;
import com.mtx.dataplatform.contracts.PublishedDatasetSnapshot;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.Optional;
import java.util.stream.Collectors;

/**
 * Data Service 已发布版本解析服务。
 *
 * <p>先固定 Publication Control 返回的 Snapshot，再按 Snapshot 携带的完整身份精确解析
 * Metadata Contract。只有逻辑对象集合和物理 Schema Digest 全部一致时，才产生可供查询规划
 * 使用的绑定上下文；本服务不解析 latest，也不执行物理查询。</p>
 */
@Service
public class PublishedDatasetReadResolutionService {

    private final PlatformManagementPublishedDatasetClient publishedDatasetClient;
    private final PlatformManagementDatasetReadContractClient readContractClient;

    @Autowired
    public PublishedDatasetReadResolutionService(
            PlatformManagementPublishedDatasetClient publishedDatasetClient,
            PlatformManagementDatasetReadContractClient readContractClient
    ) {
        this.publishedDatasetClient = Objects.requireNonNull(publishedDatasetClient, "publishedDatasetClient");
        this.readContractClient = Objects.requireNonNull(readContractClient, "readContractClient");
    }

    /**
     * Legacy snapshot-only resolution remains available for callers not yet migrated to the bound context.
     */
    public PublishedDatasetSnapshot resolve(String datasetId) {
        return findPublished(datasetId);
    }

    public ResolvedDatasetReadContext resolveContext(String datasetId) {
        PublishedDatasetSnapshot snapshot = findPublished(datasetId);
        DatasetReadContractIdentity identity = new DatasetReadContractIdentity(
                snapshot.datasetId(),
                snapshot.contractId(),
                snapshot.contractVersion(),
                snapshot.schemaVersion(),
                snapshot.contractDigest()
        );

        DatasetReadContract contract = readContractClient.resolveExact(identity);
        if (!identity.equals(contract.identity())) {
            throw new ContractBindingException("Resolved Dataset Read Contract identity does not match the published snapshot");
        }
        verifyManifestBindings(snapshot, contract);
        return new ResolvedDatasetReadContext(snapshot, contract, identity);
    }

    private PublishedDatasetSnapshot findPublished(String datasetId) {
        if (datasetId == null || datasetId.isBlank()) {
            throw new IllegalArgumentException("datasetId must not be blank");
        }
        return publishedDatasetClient.findPublished(datasetId)
                .orElseThrow(() -> new DatasetNotPublishedException(datasetId));
    }

    private void verifyManifestBindings(PublishedDatasetSnapshot snapshot, DatasetReadContract contract) {
        // One logical object may be represented by multiple physical members (for example, partitions).
        // Validate every member rather than collapsing the manifest to a single row per logical object.
        Map<String, java.util.List<PublishedDatasetSnapshot.Member>> manifestMembers = snapshot.members().stream()
                .collect(Collectors.groupingBy(PublishedDatasetSnapshot.Member::logicalObjectId));
        Map<String, LogicalObjectDefinition> contractObjects = contract.logicalObjects().stream()
                .collect(Collectors.toMap(LogicalObjectDefinition::logicalObjectId, Function.identity()));

        if (!manifestMembers.keySet().equals(contractObjects.keySet())) {
            throw new ContractBindingException(
                    "Published Manifest logical objects do not exactly match the Dataset Read Contract");
        }

        for (Map.Entry<String, LogicalObjectDefinition> entry : contractObjects.entrySet()) {
            String expectedSchemaDigest = entry.getValue().physicalMapping().schemaDigest();
            for (PublishedDatasetSnapshot.Member member : manifestMembers.get(entry.getKey())) {
                if (!expectedSchemaDigest.equals(member.schemaDigest())) {
                    throw new ContractBindingException(
                            "Published Manifest schema digest does not match the Dataset Read Contract for logical object: "
                                    + entry.getKey());
                }
            }
        }
    }

    public static class DatasetNotPublishedException extends RuntimeException {
        public DatasetNotPublishedException(String datasetId) {
            super("Dataset has no published version: " + datasetId);
        }
    }

    public static class ContractBindingException extends RuntimeException {
        public ContractBindingException(String message) {
            super(message);
        }
    }
}
