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
        return findPublished(datasetId, null, null);
    }

    /**
     * 仅返回指定历史已发布版本的快照，不套用查询执行预算。
     * 版本不可查询时抛出 {@link DatasetVersionNotQueryableException}，不回退到当前版本。
     */
    public PublishedDatasetSnapshot resolveVersion(String datasetId, String datasetVersionId) {
        return findPublished(datasetId, datasetVersionId, null);
    }

    /** 独立读取解析入口，不套用查询执行预算。 */
    public ResolvedDatasetReadContext resolveContext(String datasetId) {
        return bind(datasetId, null, null);
    }

    /**
     * 使用查询执行入口的同一个 Deadline 解析已发布读取上下文。
     * 先固定 Snapshot，再按其中的完整 Contract Identity 解析 Contract。
     */
    public ResolvedDatasetReadContext resolveContext(String datasetId, QueryExecutionDeadline deadline) {
        Objects.requireNonNull(deadline, "deadline");
        return bind(datasetId, null, deadline);
    }

    /**
     * 按显式 Dataset Version 解析读取上下文。
     *
     * <p>指定版本时只接受该历史已发布版本的快照与其绑定的精确 Contract；版本不存在或未被接受为
     * 已发布版本时抛出 {@link DatasetVersionNotQueryableException}，不静默回退到当前 Pointer 版本。
     * 权限与租户边界仍由入口认证层和 Dataset 级解析共同决定，本方法不新增旁路。</p>
     */
    public ResolvedDatasetReadContext resolveContext(String datasetId, String datasetVersionId) {
        return bind(datasetId, datasetVersionId, null);
    }

    /**
     * 按显式 Dataset Version 解析读取上下文。
     *
     * <p>指定版本时只接受该历史已发布版本的快照与其绑定的精确 Contract；版本不存在或未被接受为
     * 已发布版本时抛出 {@link DatasetVersionNotQueryableException}，不静默回退到当前 Pointer 版本。
     * 权限与租户边界仍由入口认证层和 Dataset 级解析共同决定，本方法不新增旁路。</p>
     */
    public ResolvedDatasetReadContext resolveContext(
            String datasetId,
            String datasetVersionId,
            QueryExecutionDeadline deadline
    ) {
        Objects.requireNonNull(deadline, "deadline");
        return bind(datasetId, datasetVersionId, deadline);
    }

    private ResolvedDatasetReadContext bind(
            String datasetId,
            String datasetVersionId,
            QueryExecutionDeadline deadline
    ) {
        PublishedDatasetSnapshot snapshot = findPublished(datasetId, datasetVersionId, deadline);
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

    private PublishedDatasetSnapshot findPublished(
            String datasetId,
            String datasetVersionId,
            QueryExecutionDeadline deadline
    ) {
        if (datasetId == null || datasetId.isBlank()) {
            throw new IllegalArgumentException("datasetId must not be blank");
        }
        // 空白版本标识不是合法请求：在发起任何远程调用前拒绝，避免被当作「不存在」处理。
        if (datasetVersionId != null && datasetVersionId.isBlank()) {
            throw new IllegalArgumentException("datasetVersionId must not be blank when provided");
        }
        final Optional<PublishedDatasetSnapshot> published;
        try {
            if (datasetVersionId == null) {
                // 默认路径保持既有调用与既有语义：解析 Published Pointer 当前版本。
                published = deadline == null
                        ? publishedDatasetClient.findPublished(datasetId)
                        : publishedDatasetClient.findPublished(datasetId, deadline);
            } else {
                published = publishedDatasetClient.findPublished(datasetId, datasetVersionId, deadline);
            }
        } catch (PlatformManagementPublishedDatasetClient.DatasetVersionRejectedException rejected) {
            // 未发布或 Manifest 不一致的显式版本必须明确失败，不回退到当前 Pointer 版本。
            throw new DatasetVersionNotQueryableException(
                    datasetId,
                    datasetVersionId,
                    reasonOf(rejected.platformErrorCode()),
                    rejected);
        }
        return published.orElseThrow(() -> datasetVersionId == null
                ? new DatasetNotPublishedException(datasetId)
                : new DatasetVersionNotQueryableException(
                        datasetId, datasetVersionId, DatasetVersionRejectionReason.NOT_FOUND));
    }

    /**
     * 把 Platform Management 的错误码映射为读取层的拒绝原因。
     * 未知或缺失的错误码按「未成功发布」处理：拒绝语义一致，但不会把它误报为不存在。
     */
    private static DatasetVersionRejectionReason reasonOf(String platformErrorCode) {
        if ("DATASET_VERSION_MANIFEST_INCONSISTENT".equals(platformErrorCode)) {
            return DatasetVersionRejectionReason.MANIFEST_UNAVAILABLE;
        }
        return DatasetVersionRejectionReason.NOT_PUBLISHED;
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

    /**
     * 显式请求的 Dataset Version 不可查询的细分原因。
     * 用于让 API 明确区分「不存在」「未发布」「缺少 Manifest」，同时都不回退到当前版本。
     */
    public enum DatasetVersionRejectionReason {
        /** 版本不存在，或不属于请求的 Dataset（两者对外不做区分）。 */
        NOT_FOUND,
        /** 版本存在但尚未成功发布。 */
        NOT_PUBLISHED,
        /** 版本已发布，但缺少可用的 Manifest 或成员证据。 */
        MANIFEST_UNAVAILABLE
    }

    /**
     * 显式请求的 Dataset Version 不可查询。
     *
     * <p>覆盖版本不存在、不属于该 Dataset、尚未成功发布，以及缺少可用 Manifest 的情形。
     * 无论哪种情形都不允许回退到当前 Published Pointer 版本。</p>
     */
    public static class DatasetVersionNotQueryableException extends RuntimeException {
        private final String datasetVersionId;
        private final DatasetVersionRejectionReason reason;

        public DatasetVersionNotQueryableException(
                String datasetId, String datasetVersionId, DatasetVersionRejectionReason reason) {
            this(datasetId, datasetVersionId, reason, null);
        }

        public DatasetVersionNotQueryableException(
                String datasetId,
                String datasetVersionId,
                DatasetVersionRejectionReason reason,
                Throwable cause
        ) {
            super("Dataset Version is not queryable as a committed published version: "
                    + datasetId + "/" + datasetVersionId + " (" + reason + ")", cause);
            this.datasetVersionId = datasetVersionId;
            this.reason = Objects.requireNonNull(reason, "reason");
        }

        public String datasetVersionId() {
            return datasetVersionId;
        }

        public DatasetVersionRejectionReason reason() {
            return reason;
        }
    }

    public static class ContractBindingException extends RuntimeException {
        public ContractBindingException(String message) {
            super(message);
        }
    }
}
