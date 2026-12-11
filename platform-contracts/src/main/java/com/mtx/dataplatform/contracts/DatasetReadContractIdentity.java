package com.mtx.dataplatform.contracts;

import java.util.Objects;

/**
 * Exact immutable identity used to resolve a Dataset Read Contract.
 * The digest is part of the identity so callers cannot silently substitute another definition.
 */
public record DatasetReadContractIdentity(
        String datasetId,
        String contractId,
        String contractVersion,
        String schemaVersion,
        String contractDigest
) {
    public DatasetReadContractIdentity {
        requireText(datasetId, "datasetId");
        requireText(contractId, "contractId");
        requireText(contractVersion, "contractVersion");
        requireText(schemaVersion, "schemaVersion");
        requireText(contractDigest, "contractDigest");
        if (!contractDigest.matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException("contractDigest must be a lowercase SHA-256 digest");
        }
    }

    private static void requireText(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
    }
}
