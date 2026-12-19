package com.mtx.dataplatform.platformmanagement.publication.validation;

import com.mtx.dataplatform.platformmanagement.publication.manifest.OutputManifest;
import com.mtx.dataplatform.platformmanagement.publication.manifest.PhysicalOutputVerifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.util.Objects;

/**
 * <pre>
 * 物理输出完整性 Validation Rule
 * 用途：把 Manifest 成员逐一交给受控物理验证端口，并将结果纳入固定 Rule Set 的完成裁决。
 * 1. Task/Attempt/Fencing Token/Claim Generation 和 Manifest Digest 全部来自 Loader 的不可变快照。
 * 2. NOT_FOUND/MISMATCH 映射为 FAILED；INDETERMINATE 保持不确定；只有全部成员 VERIFIED 才 PASSED。
 * 3. 不访问数据库、不修改 Intent/Publication、不把验证器异常降级为通过。
 * 4. 仅在 Manifest Registration 能力显式启用时装配，避免缺少真实存储适配器时默认放行。
 * </pre>
 */
@Component
@ConditionalOnProperty(
        prefix = "platform.publication.manifest-registration",
        name = "enabled",
        havingValue = "true"
)
public final class PhysicalOutputIntegrityValidationRule implements ValidationRule {

    public static final String RULE_ID = "PHYSICAL_OUTPUT_INTEGRITY";
    public static final String RULE_VERSION = "1";

    private final PhysicalOutputVerifier verifier;

    public PhysicalOutputIntegrityValidationRule(PhysicalOutputVerifier verifier) {
        this.verifier = Objects.requireNonNull(verifier, "verifier must be configured");
    }

    @Override
    public String ruleId() {
        return RULE_ID;
    }

    @Override
    public String ruleVersion() {
        return RULE_VERSION;
    }

    @Override
    public ValidationRuleResult evaluate(ValidationRuleContext context) {
        return evaluateMembers(context, RULE_ID, RULE_VERSION, verifier::verify);
    }

    /**
     * v1 与 v2 共用的成员遍历与结果裁决；v2 仅替换验证入口，不复制裁决逻辑。
     */
    static ValidationRuleResult evaluateMembers(
            ValidationRuleContext context,
            String ruleId,
            String ruleVersion,
            java.util.function.Function<PhysicalOutputVerifier.VerificationRequest,
                    PhysicalOutputVerifier.VerificationResult> verify
    ) {
        Objects.requireNonNull(context, "context");
        String taskId = requiredAttribute(context, "taskId");
        String attemptId = requiredAttribute(context, "attemptId");
        long fencingToken = positiveLong(requiredAttribute(context, "fencingToken"), "fencingToken");
        Long claimGeneration = context.attributes().containsKey("claimGeneration")
                ? positiveLong(context.attributes().get("claimGeneration"), "claimGeneration")
                : null;

        long failed = 0;
        boolean indeterminate = false;
        String firstDiagnostic = null;
        String firstDiagnosticRef = null;

        for (ValidationRuleContext.ManifestMember member : context.manifestMembers()) {
            OutputManifest.Member outputMember = new OutputManifest.Member(
                    member.objectKey(),
                    member.logicalObjectId(),
                    OutputManifest.ObjectKind.valueOf(member.objectKind()),
                    member.physicalLocator(),
                    member.physicalObjectVersion(),
                    member.schemaDigest(),
                    member.contentDigest(),
                    member.rowCount(),
                    member.byteSize(),
                    member.storageEngine(),
                    member.storageProfileId()
            );
            PhysicalOutputVerifier.VerificationResult result = Objects.requireNonNull(
                    verify.apply(new PhysicalOutputVerifier.VerificationRequest(
                            taskId, attemptId, fencingToken, claimGeneration,
                            context.manifestId(), context.manifestDigest(), outputMember
                    )),
                    "PhysicalOutputVerifier returned null"
            );

            switch (result.status()) {
                case VERIFIED -> { }
                case NOT_FOUND, MISMATCH -> {
                    failed++;
                    if (firstDiagnostic == null) {
                        firstDiagnostic = result.diagnosticCode();
                        firstDiagnosticRef = member.objectKey();
                    }
                }
                case INDETERMINATE -> {
                    indeterminate = true;
                    if (firstDiagnostic == null) {
                        firstDiagnostic = result.diagnosticCode();
                        firstDiagnosticRef = member.objectKey();
                    }
                }
            }
        }

        String outcome = failed > 0 ? "FAILED" : indeterminate ? "INDETERMINATE" : "PASSED";
        return new ValidationRuleResult(
                ruleId, ruleVersion, outcome,
                firstDiagnostic, firstDiagnosticRef,
                (long) context.manifestMembers().size(), failed
        );
    }

    private static String requiredAttribute(ValidationRuleContext context, String name) {
        String value = context.attributes().get(name);
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("Validation context is missing required attribute: " + name);
        }
        return value;
    }

    private static long positiveLong(String value, String name) {
        try {
            long parsed = Long.parseLong(value);
            if (parsed <= 0) throw new NumberFormatException("not positive");
            return parsed;
        } catch (NumberFormatException exception) {
            throw new IllegalArgumentException("Validation context attribute must be a positive integer: " + name, exception);
        }
    }
}
