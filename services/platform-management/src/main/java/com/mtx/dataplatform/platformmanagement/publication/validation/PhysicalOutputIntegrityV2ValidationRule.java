package com.mtx.dataplatform.platformmanagement.publication.validation;

import com.mtx.dataplatform.platformmanagement.publication.manifest.PhysicalOutputVerifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.util.Objects;

/**
 * <pre>
 * 物理输出完整性 Validation Rule v2（Worker Output v2 内容契约）
 * 用途：在 v1 完整性校验之上，读取物理内容并通过共享的 WorkerOutputContentContract 校验
 *      schemaDigest、contentDigest、byteSize、rowCount 以及 JSON rows / order_id 结构。
 * 1. 确定性内容或证据不一致（NOT_FOUND/MISMATCH）判定 FAILED；存储暂时不可读判定 INDETERMINATE。
 * 2. 成员遍历与结果裁决与 v1 共用，仅验证入口不同；v1 规则的行为保持不变。
 * 3. 仅由 DATA_PLATFORM_POC/2 规则集引用；不访问数据库，不修改任何发布状态。
 * </pre>
 */
@Component
@ConditionalOnProperty(
        prefix = "platform.publication.manifest-registration",
        name = "enabled",
        havingValue = "true"
)
public final class PhysicalOutputIntegrityV2ValidationRule implements ValidationRule {

    public static final String RULE_ID = PhysicalOutputIntegrityValidationRule.RULE_ID;
    public static final String RULE_VERSION = "2";

    private final PhysicalOutputVerifier verifier;

    public PhysicalOutputIntegrityV2ValidationRule(PhysicalOutputVerifier verifier) {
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
        return PhysicalOutputIntegrityValidationRule.evaluateMembers(
                context, RULE_ID, RULE_VERSION, verifier::verifyWorkerOutputV2);
    }
}
