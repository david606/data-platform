package com.mtx.dataplatform.contracts;

import java.util.Objects;

/**
 * 用于解析 Dataset Read Contract 的精确不可变身份。
 * 摘要属于身份的一部分，因此调用方无法悄悄替换成另一个定义。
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
