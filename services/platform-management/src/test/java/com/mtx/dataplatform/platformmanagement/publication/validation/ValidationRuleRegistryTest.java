package com.mtx.dataplatform.platformmanagement.publication.validation;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ValidationRuleRegistryTest {

    @Test
    void shouldResolveOnlyExactRuleIdAndVersion() {
        ValidationRule v1 = rule("schema-valid", "1");
        ValidationRule v2 = rule("schema-valid", "2");
        ValidationRuleRegistry registry = new ValidationRuleRegistry(List.of(v1, v2));

        assertThat(registry.resolve("schema-valid", "1")).isSameAs(v1);
        assertThat(registry.resolve("schema-valid", "2")).isSameAs(v2);
        assertThatThrownBy(() -> registry.resolve("schema-valid", "latest"))
                .isInstanceOf(ValidationRuleRegistry.ValidationRuleImplementationMissingException.class);
        assertThatThrownBy(() -> registry.resolve("schema-valid", "3"))
                .isInstanceOf(ValidationRuleRegistry.ValidationRuleImplementationMissingException.class);
    }

    @Test
    void shouldRejectDuplicateImplementationForSameVersion() {
        assertThatThrownBy(() -> new ValidationRuleRegistry(List.of(
                rule("schema-valid", "1"), rule("schema-valid", "1")
        ))).isInstanceOf(ValidationRuleRegistry.DuplicateValidationRuleException.class);
    }

    @Test
    void shouldRequireImmutableContextAndSha256ManifestDigest() {
        var context = new ValidationRuleContext(
                "run-1", "intent-1", "contract-v1", "manifest-1", "a".repeat(64),
                "quality", "v1", List.of(member()), Map.of("format", "json")
        );
        assertThat(context.attributes()).containsEntry("format", "json");
        assertThatThrownBy(() -> context.attributes().put("new", "value"))
                .isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> new ValidationRuleContext(
                "run-1", "intent-1", "contract-v1", "manifest-1", "not-a-digest",
                "quality", "v1", List.of(member()), Map.of()
        )).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> context.manifestMembers().clear())
                .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void shouldRejectInvalidRuleResultCountsAndStatuses() {
        assertThatThrownBy(() -> new ValidationRuleResult(
                "row-count", "1", "UNKNOWN", null, null, 1L, 0L
        )).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ValidationRuleResult(
                "row-count", "1", "FAILED", null, null, 1L, 2L
        )).isInstanceOf(IllegalArgumentException.class);
    }

    private static ValidationRuleContext.ManifestMember member() {
        return new ValidationRuleContext.ManifestMember(
                "orders", "orders", "TABLE", "doris://db/orders", "v1",
                "b".repeat(64), null, 10L, 1024L, null, null
        );
    }

    private static ValidationRule rule(String id, String version) {
        return new ValidationRule() {
            @Override public String ruleId() { return id; }
            @Override public String ruleVersion() { return version; }
            @Override public ValidationRuleResult evaluate(ValidationRuleContext context) {
                return new ValidationRuleResult(id, version, "PASSED", null, null, 0L, 0L);
            }
        };
    }
}
