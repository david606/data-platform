package com.mtx.dataplatform.platformmanagement.publication.manifest;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * <pre>
 * Output Manifest 注册能力装配
 * 用途：仅在明确启用注册能力时创建 Parser，并要求提供真实物理定位隔离策略。
 * 1. 默认关闭注册能力，避免尚未接入真实存储适配器时影响现有 Platform Management 启动。
 * 2. 启用后缺少 AttemptPhysicalLocatorValidator 或 OutputManifestResolver 必须导致应用装配失败。
 * 3. 不在生产环境提供 Fake、默认放行或空实现。
 * </pre>
 */
@Configuration
@ConditionalOnProperty(
        prefix = "platform.publication.manifest-registration",
        name = "enabled",
        havingValue = "true"
)
public class OutputManifestRegistrationConfiguration {

    /**
     * <pre>
     * 创建 Output Manifest V1 解析器
     * 用途：将真实 Attempt 物理定位隔离策略显式注入通用正文解析器。
     * </pre>
     */
    @Bean
    public OutputManifestParser outputManifestParser(
            AttemptPhysicalLocatorValidator physicalLocatorValidator
    ) {
        return new OutputManifestParser(physicalLocatorValidator);
    }
}
