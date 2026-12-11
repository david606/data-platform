package com.mtx.dataplatform.platformmanagement.publication.validation;

import java.util.Map;
import java.util.Objects;

/**
 * 单次 Validation Run 的不可变规则执行上下文。
 *
 * <p>上下文携带启动时固定的版本和内容摘要。扩展属性只允许传递已解析的只读标量，
 * 规则实现不得通过它重新解析 latest 或覆盖固定快照。</p>
 */
public record ValidationRuleContext(
        String validationRunId,
        String writeIntentId,
        String contractVersion,
        String manifestId,
        String manifestDigest,
        String ruleSetId,
        String ruleSetVersion,
        Map<String, String> attributes
) {
    public ValidationRuleContext {
        requireText(validationRunId, "validationRunId");
        requireText(writeIntentId, "writeIntentId");
        requireText(contractVersion, "contractVersion");
        requireText(manifestId, "manifestId");
        requireText(manifestDigest, "manifestDigest");
        requireText(ruleSetId, "ruleSetId");
        requireText(ruleSetVersion, "ruleSetVersion");
        if (!manifestDigest.matches("[0-9a-fA-F]{64}")) {
            throw new IllegalArgumentException("manifestDigest must be a 64-character SHA-256 hex value");
        }
        attributes = Map.copyOf(Objects.requireNonNull(attributes, "attributes"));
        attributes.forEach((key, value) -> {
            requireText(key, "attribute key");
            Objects.requireNonNull(value, "attribute value");
        });
    }

    private static void requireText(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
    }
}
