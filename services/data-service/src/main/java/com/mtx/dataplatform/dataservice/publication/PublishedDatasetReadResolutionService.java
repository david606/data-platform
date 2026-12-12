package com.mtx.dataplatform.dataservice.publication;

import com.mtx.dataplatform.contracts.DatasetReadContract;
import com.mtx.dataplatform.contracts.DatasetReadContractIdentity;
import com.mtx.dataplatform.contracts.LogicalObjectDefinition;
import com.mtx.dataplatform.contracts.PublishedDatasetSnapshot;
import com.mtx.dataplatform.dataservice.queryexecution.QueryExecutionDeadline;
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
 *
 * <p>查询执行必须传入入口创建的同一个 Deadline。先用它请求 Published Snapshot，
 * 快照固定后再用同一个实例按完整 Contract Identity 请求 Contract。
 * 两次调用各自读取当时的剩余预算；预算耗尽时不再发起对应的 HTTP 请求。
 * 不带 Deadline 的入口供独立读取解析 API 使用，不在这里另起一份执行预算。</p>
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
     * 仅返回已发布快照的兼容入口，不套用查询执行预算。
     */
    public PublishedDatasetSnapshot resolve(String datasetId) {
        return findPublished(datasetId, null);
    }

    /** 独立读取解析入口，不套用查询执行预算。 */
    public ResolvedDatasetReadContext resolveContext(String datasetId) {
        return bind(datasetId, null);
    }

    /**
     * 使用查询执行入口的同一个 Deadline 解析已发布读取上下文。
     * 先固定 Snapshot，再按其中的完整 Contract Identity 解析 Contract。
     */
    public ResolvedDatasetReadContext resolveContext(String datasetId, QueryExecutionDeadline deadline) {
        Objects.requireNonNull(deadline, "deadline");
        return bind(datasetId, deadline);
    }

    private ResolvedDatasetReadContext bind(String datasetId, QueryExecutionDeadline deadline) {
        PublishedDatasetSnapshot snapshot = findPublished(datasetId, deadline);
        DatasetReadContractIdentity identity = new DatasetReadContractIdentity(
                snapshot.datasetId(),
                snapshot.contractId(),
                snapshot.contractVersion(),
                snapshot.schemaVersion(),
                snapshot.contractDigest()
        );

        DatasetReadContract contract = deadline == null
                ? readContractClient.resolveExact(identity)
                : readContractClient.resolveExact(identity, deadline);
        if (!identity.equals(contract.identity())) {
            throw new ContractBindingException(
                    "Resolved Dataset Read Contract identity does not match the published snapshot");
        }
        verifyManifestBindings(snapshot, contract);
        return new ResolvedDatasetReadContext(snapshot, contract, identity);
    }

    private PublishedDatasetSnapshot findPublished(String datasetId, QueryExecutionDeadline deadline) {
        if (datasetId == null || datasetId.isBlank()) {
            throw new IllegalArgumentException("datasetId must not be blank");
        }
        Optional<PublishedDatasetSnapshot> published = deadline == null
                ? publishedDatasetClient.findPublished(datasetId)
                : publishedDatasetClient.findPublished(datasetId, deadline);
        return published.orElseThrow(() -> new DatasetNotPublishedException(datasetId));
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
