package com.mtx.dataplatform.platformmanagement.publication.manifest;

import com.mtx.dataplatform.contracts.poc.WorkerOutputContentContract;

/**
 * Worker Output v2 内容验证的共用步骤：在完整性（版本、摘要、大小、Schema Digest）已通过之后，
 * 使用与 Writer、Reader 相同的 {@link WorkerOutputContentContract} 校验内容并核对 rowCount。
 *
 * <p>契约违反是确定性结果，映射为 MISMATCH；诊断码直接使用共享契约的稳定错误码。
 * 读取存储的瞬态失败不在这里出现，由各存储适配器返回 INDETERMINATE。</p>
 */
final class WorkerOutputV2Verification {

    static final String ROW_COUNT_REQUIRED = "ROW_COUNT_REQUIRED";
    static final String ROW_COUNT_MISMATCH = "ROW_COUNT_MISMATCH";

    private WorkerOutputV2Verification() {
    }

    static PhysicalOutputVerifier.VerificationResult verifyContent(
            OutputManifest.Member member,
            byte[] content,
            String objectVersion,
            String schemaDigest,
            String contentDigest,
            long byteSize
    ) {
        final WorkerOutputContentContract.Decoded decoded;
        try {
            decoded = WorkerOutputContentContract.decode(content);
        } catch (WorkerOutputContentContract.WorkerOutputContentException exception) {
            return PhysicalOutputVerifier.VerificationResult.mismatch(
                    exception.code(), objectVersion, schemaDigest, contentDigest, null, byteSize);
        }
        long actualRows = decoded.rowCount();
        if (member.rowCount() == null) {
            return PhysicalOutputVerifier.VerificationResult.mismatch(
                    ROW_COUNT_REQUIRED, objectVersion, schemaDigest, contentDigest, actualRows, byteSize);
        }
        if (member.rowCount() != actualRows) {
            return PhysicalOutputVerifier.VerificationResult.mismatch(
                    ROW_COUNT_MISMATCH, objectVersion, schemaDigest, contentDigest, actualRows, byteSize);
        }
        return PhysicalOutputVerifier.VerificationResult.verified(
                objectVersion, schemaDigest, contentDigest, actualRows, byteSize);
    }
}
