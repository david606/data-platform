package com.mtx.dataplatform.platformmanagement.publication.validation;

import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.List;

/**
 * <pre>
 * 最小 POC 的固定 Validation Rule Set 装配。
 * 用途：在真实 Manifest Registration 能力启用时，幂等登记固定的 POC 规则集版本（/1 历史规则、/2 Worker Output v2 规则）。
 * 规则成员由服务端代码固定，调用方不能通过请求增删规则或替换版本定义。
 * 未启用真实 Manifest/物理验证适配器时，不登记该规则集，避免形成可被误用的空验证通道。
 * </pre>
 */
@Configuration
@ConditionalOnProperty(prefix = "platform.publication.manifest-registration", name = "enabled", havingValue = "true")
public class PocValidationRuleSetConfiguration {
    public static final String RULE_SET_ID = "DATA_PLATFORM_POC";
    public static final String RULE_SET_VERSION = "1";
    /** Worker Output v2 内容契约规则集；v1 规则集与其已发布历史保持不变。 */
    public static final String RULE_SET_VERSION_V2 = "2";

    @Bean
    ApplicationRunner registerPocValidationRuleSet(ValidationRuleSetRegistryService registry) {
        return arguments -> {
            registry.register(new ValidationRuleSetRegistryService.RegisterRuleSetCommand(
                    RULE_SET_ID, RULE_SET_VERSION,
                    List.of(new ValidationRuleSetRegistryService.RuleDefinition(
                            PhysicalOutputIntegrityValidationRule.RULE_ID,
                            PhysicalOutputIntegrityValidationRule.RULE_VERSION,
                            true
                    ))
            ));
            registry.register(new ValidationRuleSetRegistryService.RegisterRuleSetCommand(
                    RULE_SET_ID, RULE_SET_VERSION_V2,
                    List.of(new ValidationRuleSetRegistryService.RuleDefinition(
                            PhysicalOutputIntegrityV2ValidationRule.RULE_ID,
                            PhysicalOutputIntegrityV2ValidationRule.RULE_VERSION,
                            true
                    ))
            ));
        };
    }
}
