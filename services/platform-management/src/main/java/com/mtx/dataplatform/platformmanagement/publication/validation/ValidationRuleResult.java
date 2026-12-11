package com.mtx.dataplatform.platformmanagement.publication.validation;

/**
 * 规则执行的标准化结果；不代表整个 Validation Run 已完成。
 */
public record ValidationRuleResult(
        String ruleId,
        String ruleVersion,
        String result,
        String diagnosticCode,
        String diagnosticRef,
        Long evaluatedCount,
        Long failedCount
) {
    public ValidationRuleResult {
        requireText(ruleId, "ruleId");
        requireText(ruleVersion, "ruleVersion");
        requireText(result, "result");
        if (!java.util.List.of("PASSED", "FAILED", "INDETERMINATE", "SKIPPED").contains(result)) {
            throw new IllegalArgumentException("Unsupported rule result: " + result);
        }
        if (evaluatedCount != null && evaluatedCount < 0
                || failedCount != null && failedCount < 0) {
            throw new IllegalArgumentException("Rule counts must not be negative");
        }
        if (evaluatedCount != null && failedCount != null && failedCount > evaluatedCount) {
            throw new IllegalArgumentException("failedCount must not exceed evaluatedCount");
        }
        if (diagnosticCode != null && diagnosticCode.length() > 128
                || diagnosticRef != null && diagnosticRef.length() > 512) {
            throw new IllegalArgumentException("Rule diagnostic field exceeds storage limits");
        }
    }

    private static void requireText(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
    }
}
