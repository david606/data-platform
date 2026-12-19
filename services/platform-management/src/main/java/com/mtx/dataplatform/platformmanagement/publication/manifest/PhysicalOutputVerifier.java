package com.mtx.dataplatform.platformmanagement.publication.manifest;

import java.util.Objects;

/**
 * <pre>
 * 物理输出对象验证扩展端口
 * 用途：在 Manifest 登记之后、数据集发布之前，验证 Manifest 声明的物理对象确实存在且与固定证据一致。
 * 1. 实现负责按受控 locator 读取对象元数据或内容，并核验可用的版本、Schema Digest、
 *    Content Digest、Row Count 和 Byte Size；Manifest 未提供的可选证据不得自行推断。
 * 2. 验证必须绑定 Task、Attempt、Fencing Token、Claim Generation、Manifest 和成员身份，
 *    不得只按物理路径验证后复用到其他执行。
 * 3. NOT_FOUND 与 MISMATCH 是确定性对象结果；INDETERMINATE 表示超时、权限或存储依赖状态不确定。
 * 4. 本端口不访问控制面数据库、不更新 Validation/Intent/Publication 状态，也不执行发布或自动恢复。
 * 5. 当前只定义 SPI 契约，不提供默认放行实现；没有真实 Verifier 时不得把 Manifest 登记视为物理验证通过。
 * </pre>
 */
public interface PhysicalOutputVerifier {

    /**
     * 验证单个 Manifest 成员所引用的物理对象。
     *
     * @param request 已固定的执行身份、Manifest 身份及成员声明
     * @return 明确分类的验证结果；依赖故障必须返回 INDETERMINATE，不能伪装成 NOT_FOUND
     */
    VerificationResult verify(VerificationRequest request);

    /**
     * 按 Worker Output v2 内容契约验证单个成员（PHYSICAL_OUTPUT_INTEGRITY/2 使用）。
     *
     * <p>实现必须先完成 {@link #verify} 同等的完整性校验（对象版本、Content Digest、Byte Size），
     * 并要求 Schema Digest 等于 worker-output-v2 的摘要；随后读取物理内容，通过共享的
     * {@code WorkerOutputContentContract} 校验严格 UTF-8、JSON rows 与 order_id，并要求 Manifest rowCount
     * 等于 rows 数组长度。确定性内容错误返回 MISMATCH；存储暂时不可读返回 INDETERMINATE。</p>
     *
     * <p>默认实现不支持 v2，并以 MISMATCH 关闭失败，避免未实现的验证器放行 v2 Manifest。</p>
     */
    default VerificationResult verifyWorkerOutputV2(VerificationRequest request) {
        return VerificationResult.mismatch(
                "WORKER_OUTPUT_V2_VERIFICATION_UNSUPPORTED", null, null, null, null, null);
    }

    /**
     * 一次物理对象验证的完整绑定上下文。
     * manifestDigest 是 Manifest 原始正文 bytes 的 SHA-256，不是重新序列化后的摘要。
     */
    record VerificationRequest(
            String taskId,
            String attemptId,
            long fencingToken,
            Long claimGeneration,
            String manifestId,
            String manifestDigest,
            OutputManifest.Member member
    ) {
        public VerificationRequest {
            requireText(taskId, "taskId");
            requireText(attemptId, "attemptId");
            requireText(manifestId, "manifestId");
            if (fencingToken <= 0 || (claimGeneration != null && claimGeneration <= 0)) {
                throw new IllegalArgumentException("Execution fencing identity is invalid");
            }
            if (manifestDigest == null || !manifestDigest.matches("[0-9a-fA-F]{64}")) {
                throw new IllegalArgumentException("manifestDigest must be a SHA-256 hex value");
            }
            Objects.requireNonNull(member, "member must not be null");
        }
    }

    enum Status {
        /** 对象存在，且实现已核验 Manifest 声明的全部可用证据。 */
        VERIFIED,
        /** 存储明确确认对象不存在。 */
        NOT_FOUND,
        /** 对象存在，但版本、归属或内容证据与 Manifest 声明冲突。 */
        MISMATCH,
        /** 存储读取或验证过程不确定，调用方应按策略重试或保持阻塞。 */
        INDETERMINATE
    }

    /**
     * 物理验证结果及可供审计的观测值。
     * observed* 字段允许为空，因为不同存储后端能提供的证据不同；
     * VERIFIED 只能在实现已验证 Manifest 中所有已声明证据后返回。
     */
    record VerificationResult(
            Status status,
            String diagnosticCode,
            String observedObjectVersion,
            String observedSchemaDigest,
            String observedContentDigest,
            Long observedRowCount,
            Long observedByteSize
    ) {
        public VerificationResult {
            Objects.requireNonNull(status, "status must not be null");
            if (diagnosticCode != null && diagnosticCode.isBlank()) {
                throw new IllegalArgumentException("diagnosticCode must be null or non-blank");
            }
            if (status == Status.VERIFIED && diagnosticCode != null) {
                throw new IllegalArgumentException("VERIFIED result must not carry a failure diagnostic");
            }
            if (status != Status.VERIFIED && diagnosticCode == null) {
                throw new IllegalArgumentException("Non-verified result requires a diagnosticCode");
            }
            if ((observedRowCount != null && observedRowCount < 0)
                    || (observedByteSize != null && observedByteSize < 0)) {
                throw new IllegalArgumentException("Observed counts and sizes must not be negative");
            }
        }

        public static VerificationResult verified(
                String objectVersion,
                String schemaDigest,
                String contentDigest,
                Long rowCount,
                Long byteSize
        ) {
            return new VerificationResult(
                    Status.VERIFIED, null, objectVersion, schemaDigest, contentDigest, rowCount, byteSize
            );
        }

        public static VerificationResult notFound(String diagnosticCode) {
            return new VerificationResult(Status.NOT_FOUND, diagnosticCode, null, null, null, null, null);
        }

        public static VerificationResult mismatch(
                String diagnosticCode,
                String objectVersion,
                String schemaDigest,
                String contentDigest,
                Long rowCount,
                Long byteSize
        ) {
            return new VerificationResult(
                    Status.MISMATCH, diagnosticCode, objectVersion, schemaDigest, contentDigest, rowCount, byteSize
            );
        }

        public static VerificationResult indeterminate(String diagnosticCode) {
            return new VerificationResult(Status.INDETERMINATE, diagnosticCode, null, null, null, null, null);
        }
    }

    private static void requireText(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
    }
}
