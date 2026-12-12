package com.mtx.dataplatform.dataservice.publication;

import com.mtx.dataplatform.contracts.DatasetReadContract;
import com.mtx.dataplatform.contracts.DatasetReadContractIdentity;
import com.mtx.dataplatform.contracts.PublishedDatasetSnapshot;

import java.util.Objects;

/**
 * Immutable read boundary that binds one published physical snapshot to its exact logical contract.
 * Query planning must consume this value rather than independently resolving a pointer or contract.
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
