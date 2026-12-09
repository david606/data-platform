package com.mtx.dataplatform.observability;

import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;

@AutoConfiguration
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
public /**
 * <pre>
 * 平台可观测性自动配置
 * 用途：在 Servlet Web 应用中自动注册请求关联 ID 过滤器。
 * 1. 仅在 Servlet Web Application 条件满足时生效。
 * 2. 过滤器顺序固定为 10，使请求处理早期即可建立日志关联上下文。
 * </pre>
 */
class PlatformObservabilityAutoConfiguration {
    @Bean
    /**
     * <pre>
     * 注册请求关联 ID 过滤器
     * 用途：将 CorrelationIdFilter 应用于全部 Servlet URL。
     * </pre>
     */
    FilterRegistrationBean<CorrelationIdFilter> correlationIdFilterRegistration() {
        FilterRegistrationBean<CorrelationIdFilter> registration = new FilterRegistrationBean<>();
        registration.setFilter(new CorrelationIdFilter());
        registration.setOrder(10);
        registration.addUrlPatterns("/*");
        return registration;
    }
}
