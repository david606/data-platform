package com.mtx.dataplatform.platformmanagement.publication.validation;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * <pre>
 * Rule Set 版本登记真实 MySQL 集成测试。
 * 验证定义摘要稳定、同版本相同定义幂等、同版本不同定义不可覆盖。
 * </pre>
 */
@ActiveProfiles("test")
@SpringBootTest(properties = "spring.cloud.nacos.discovery.enabled=false")
class ValidationRuleSetRegistryServiceIntegrationTest {

    @Autowired
    private ValidationRuleSetRegistryService registry;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Test
    void shouldRegisterImmutableVersionAndReturnSameDefinitionIdempotently() {
        String id = "quality-" + UUID.randomUUID().toString().replace("-", "");
        var rules = List.of(
                new ValidationRuleSetRegistryService.RuleDefinition("schema-valid", "2", true),
                new ValidationRuleSetRegistryService.RuleDefinition("row-count", "1", false)
        );
        var first = registry.register(new ValidationRuleSetRegistryService.RegisterRuleSetCommand(id, "v1", rules));
        var retry = registry.register(new ValidationRuleSetRegistryService.RegisterRuleSetCommand(
                id, "v1", List.of(rules.get(1), rules.get(0))
        ));

        assertThat(first.created()).isTrue();
        assertThat(retry.created()).isFalse();
        assertThat(retry.definitionDigest()).isEqualTo(first.definitionDigest());
        assertThat(registry.findRules(id, "v1")).containsExactly(
                new ValidationRuleSetRegistryService.RuleDefinition("row-count", "1", false),
                new ValidationRuleSetRegistryService.RuleDefinition("schema-valid", "2", true)
        );

        assertThatThrownBy(() -> registry.register(
                new ValidationRuleSetRegistryService.RegisterRuleSetCommand(
                        id, "v1", List.of(new ValidationRuleSetRegistryService.RuleDefinition("schema-valid", "3", true))
                )
        )).isInstanceOf(ValidationRuleSetRegistryService.RuleSetVersionConflictException.class);

        assertThat(jdbcTemplate.queryForObject("""
                SELECT rule_count FROM dataset_validation_rule_set
                WHERE rule_set_id = ? AND rule_set_version = 'v1'
                """, Integer.class, id)).isEqualTo(2);
    }

    @Test
    void shouldRejectEmptyOrDuplicateRuleDefinitions() {
        assertThatThrownBy(() -> registry.register(
                new ValidationRuleSetRegistryService.RegisterRuleSetCommand("empty-set", "v1", List.of())
        )).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> registry.register(
                new ValidationRuleSetRegistryService.RegisterRuleSetCommand("duplicate-set", "v1", List.of(
                        new ValidationRuleSetRegistryService.RuleDefinition("same", "1", true),
                        new ValidationRuleSetRegistryService.RuleDefinition("same", "2", false)
                ))
        )).isInstanceOf(IllegalArgumentException.class);
    }
}
