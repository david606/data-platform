package com.mtx.dataplatform.platformmanagement.publication.validation;

import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * 按 Validation Run 固定的 Rule Set 顺序执行规则，并生成 Completion Service 可接收的结果。
 *
 * <p>此服务不持有数据库事务，也不自行完成 Validation Run。任一规则缺少实现、
 * 抛出异常或返回身份不匹配时，执行立即失败关闭；调用方不得将部分结果提交为 PASSED。</p>
 */
@Service
public class ValidationRuleExecutionService {

    private final ValidationRuleSetRegistryService ruleSets;
    private final ValidationRuleRegistry registry;

    public ValidationRuleExecutionService(
            ValidationRuleSetRegistryService ruleSets,
            ValidationRuleRegistry registry
    ) {
        this.ruleSets = ruleSets;
        this.registry = registry;
    }

    public List<ValidationRunCompletionService.RuleOutcome> execute(ValidationRuleContext context) {
        Objects.requireNonNull(context, "context");
        List<ValidationRuleSetRegistryService.RuleDefinition> definitions =
                ruleSets.findRules(context.ruleSetId(), context.ruleSetVersion());
        if (definitions.isEmpty()) {
            throw new EmptyValidationRuleSetException(context.ruleSetId(), context.ruleSetVersion());
        }

        List<ValidationRunCompletionService.RuleOutcome> outcomes = new ArrayList<>(definitions.size());
        Set<String> seen = new HashSet<>();
        for (ValidationRuleSetRegistryService.RuleDefinition definition : definitions) {
            ValidationRule rule = registry.resolve(definition.ruleId(), definition.ruleVersion());
            ValidationRuleResult result = Objects.requireNonNull(
                    rule.evaluate(context),
                    "ValidationRule returned null: " + definition.ruleId() + "/" + definition.ruleVersion()
            );
            if (!definition.ruleId().equals(result.ruleId())
                    || !definition.ruleVersion().equals(result.ruleVersion())) {
                throw new RuleResultIdentityMismatchException(
                        definition.ruleId(), definition.ruleVersion(), result.ruleId(), result.ruleVersion()
                );
            }
            if (!seen.add(result.ruleId())) {
                throw new IllegalStateException("Duplicate rule result: " + result.ruleId());
            }
            if (definition.required() && "SKIPPED".equals(result.result())) {
                throw new RequiredRuleSkippedException(definition.ruleId());
            }
            outcomes.add(new ValidationRunCompletionService.RuleOutcome(
                    result.ruleId(), result.ruleVersion(), result.result(),
                    result.diagnosticCode(), result.diagnosticRef(),
                    result.evaluatedCount(), result.failedCount()
            ));
        }
        return List.copyOf(outcomes);
    }

    public static class EmptyValidationRuleSetException extends IllegalStateException {
        public EmptyValidationRuleSetException(String id, String version) {
            super("Validation Rule Set is empty or not registered: " + id + "/" + version);
        }
    }

    public static class RuleResultIdentityMismatchException extends IllegalStateException {
        public RuleResultIdentityMismatchException(
                String expectedId, String expectedVersion, String actualId, String actualVersion
        ) {
            super("Validation rule result identity mismatch: expected " + expectedId + "/" + expectedVersion
                    + " but received " + actualId + "/" + actualVersion);
        }
    }

    public static class RequiredRuleSkippedException extends IllegalStateException {
        public RequiredRuleSkippedException(String id) {
            super("A required ValidationRule cannot return SKIPPED: " + id);
        }
    }
}
