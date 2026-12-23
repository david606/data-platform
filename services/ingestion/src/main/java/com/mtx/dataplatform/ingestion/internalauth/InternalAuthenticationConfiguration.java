package com.mtx.dataplatform.ingestion.internalauth;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;

/**
 * <pre>
 * 把原始报文读取接口的认证过滤器挂到 Servlet 过滤器链。
 *
 * 只注册一个过滤器、只保护一个路径，不引入 Spring Security：
 * 引入完整安全框架会改变九个服务的启动依赖与调试体验，超出本轮范围。
 *
 * 顺序设为最高优先级，确保认证先于任何 Controller 逻辑执行。
 * </pre>
 */
@Configuration(proxyBeanMethods = false)
public class InternalAuthenticationConfiguration {

    @Bean
    public FilterRegistrationBean<RawPayloadAuthenticationFilter> rawPayloadAuthenticationFilter(
            InternalServiceTokenVerifier tokenVerifier,
            InternalAccessAuditor auditor,
            ObjectMapper objectMapper) {
        FilterRegistrationBean<RawPayloadAuthenticationFilter> registration =
                new FilterRegistrationBean<>(new RawPayloadAuthenticationFilter(
                        tokenVerifier, auditor, objectMapper));
        registration.addUrlPatterns("/internal/ingestion/records/*");
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE);
        registration.setName("rawPayloadAuthenticationFilter");
        return registration;
    }
}
