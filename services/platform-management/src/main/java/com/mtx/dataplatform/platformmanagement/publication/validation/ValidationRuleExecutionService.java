package com.mtx.dataplatform.platformmanagement.publication.validation;

import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * 按 Validation Run 数据库固定的 Rule Set 顺序执行规则。
 *
 * <p>执行入口只接受 Run ID 和执行令牌；可信上下文由 Snapshot Loader 加载，
 * 不允许调用方自行构造或替换 Manifest/Contract/Rule Set 快照。</p>
 * <p>规则执行发生在 Loader 的短只读事务之外。任一规则缺少实现、抛出异常或返回身份
 * 不匹配时，执行立即失败关闭；调用方不得将部分结果提交为 PASSED。</p>
 */
@Service
public class ValidationRuleExecutionService {

    private final ValidationRuleContextSnapshotLoader contextLoader;
    private final ValidationRuleRegistry registry;

    public ValidationRuleExecutionService(
            ValidationRuleContextSnapshotLoader contextLoader,
            ValidationRuleRegistry registry
    ) {
        this.contextLoader = contextLoader;
        this.registry = registry;
    }

    public List<ValidationRunCompletionService.RuleOutcome> execute(
            String validationRunId,
            String executionToken
    ) {
        ValidationRuleContextSnapshotLoader.LoadedSnapshot snapshot =
                contextLoader.loadSnapshot(validationRunId, executionToken);
        ValidationRuleContext context = snapshot.context();
        List<ValidationRuleSetRegistryService.RuleDefinition> definitions = snapshot.ruleDefinitions();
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
