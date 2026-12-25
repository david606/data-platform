package com.mtx.dataplatform.dataservice.publication;

import com.mtx.dataplatform.contracts.DatasetReadContract;
import com.mtx.dataplatform.contracts.DatasetReadContractIdentity;
import com.mtx.dataplatform.contracts.PublishedDatasetSnapshot;

import java.util.Objects;

/**
 * 不可变的读取边界：把一个已发布的物理快照绑定到它精确对应的逻辑契约。
 * 查询规划必须消费这个值，而不是各自独立去解析 pointer 或契约。
 */
public record ResolvedDatasetReadContext(
        PublishedDatasetSnapshot snapshot,
        DatasetReadContract contract,
        DatasetReadContractIdentity contractIdentity
) {
    public ResolvedDatasetReadContext {
        Objects.requireNonNull(snapshot, "snapshot");
        Objects.requireNonNull(contract, "contract");
        Objects.requireNonNull(contractIdentity, "contractIdentity");
        if (!contractIdentity.equals(contract.identity())) {
            throw new IllegalArgumentException("Resolved contract identity does not match the contract");
        }
        if (!snapshot.datasetId().equals(contractIdentity.datasetId())
                || !snapshot.contractId().equals(contractIdentity.contractId())
                || !snapshot.contractVersion().equals(contractIdentity.contractVersion())
                || !snapshot.schemaVersion().equals(contractIdentity.schemaVersion())
                || !snapshot.contractDigest().equals(contractIdentity.contractDigest())) {
            throw new IllegalArgumentException("Published snapshot does not match the exact contract identity");
        }
    }
}
