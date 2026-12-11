package com.mtx.dataplatform.platformmanagement.publication.validation;

import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 进程内规则实现注册表。
 *
 * <p>仅注册 Spring 明确提供的 ValidationRule Bean；按 Rule ID + Version 精确解析，
 * 不执行动态类加载，也不提供 latest 或版本回退行为。</p>
 */
@Component
public class ValidationRuleRegistry {

    private final Map<RuleKey, ValidationRule> rules;

    public ValidationRuleRegistry(List<ValidationRule> implementations) {
        Map<RuleKey, ValidationRule> indexed = new HashMap<>();
        for (ValidationRule implementation : implementations) {
            Objects.requireNonNull(implementation, "validation rule");
            RuleKey key = new RuleKey(
                    requireText(implementation.ruleId(), "ruleId"),
                    requireText(implementation.ruleVersion(), "ruleVersion")
            );
            if (indexed.putIfAbsent(key, implementation) != null) {
                throw new DuplicateValidationRuleException(key.ruleId(), key.ruleVersion());
            }
        }
        this.rules = Map.copyOf(indexed);
    }

    public ValidationRule resolve(String ruleId, String ruleVersion) {
        RuleKey key = new RuleKey(
                requireText(ruleId, "ruleId"),
                requireText(ruleVersion, "ruleVersion")
        );
        ValidationRule rule = rules.get(key);
        if (rule == null) {
            throw new ValidationRuleImplementationMissingException(key.ruleId(), key.ruleVersion());
        }
        return rule;
    }

    public int size() {
        return rules.size();
    }

    private static String requireText(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
        return value;
    }

    private record RuleKey(String ruleId, String ruleVersion) { }

    public static class DuplicateValidationRuleException extends IllegalStateException {
        public DuplicateValidationRuleException(String id, String version) {
            super("Duplicate ValidationRule implementation: " + id + "/" + version);
        }
    }

    public static class ValidationRuleImplementationMissingException extends IllegalStateException {
        public ValidationRuleImplementationMissingException(String id, String version) {
            super("ValidationRule implementation is not registered: " + id + "/" + version);
        }
    }
}
