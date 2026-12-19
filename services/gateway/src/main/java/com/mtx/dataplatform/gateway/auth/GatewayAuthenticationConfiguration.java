package com.mtx.dataplatform.gateway.auth;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;

/**
 * <pre>
 * 注册业务 API 认证过滤器。
 * 用途：把 {@link CallerAuthenticationFilter} 挂到 Servlet 过滤器链，并保证它在
 *      Gateway 的路由转发之前执行。
 *
 * 顺序说明：
 * 1. 使用 {@link Ordered#HIGHEST_PRECEDENCE} 之后的较高优先级，确保在 Gateway 的
 *    HandlerFunction 之前完成认证与身份头替换。
 * 2. 过滤器自身只对 /api/** 生效，不影响 /actuator/** 与未登记路径。
 * 3. 不使用 {@code @Component} 直接注册，以便显式控制 URL 模式与顺序。
 * </pre>
 */
@Configuration(proxyBeanMethods = false)
public class GatewayAuthenticationConfiguration {

    @Bean
    public FilterRegistrationBean<CallerAuthenticationFilter> callerAuthenticationFilter(
            CallerAuthenticationClient authenticationClient
    ) {
        FilterRegistrationBean<CallerAuthenticationFilter> registration =
                new FilterRegistrationBean<>(new CallerAuthenticationFilter(
                        authenticationClient, new ObjectMapper()));
        registration.addUrlPatterns("/api/*");
        // 在 Gateway 路由转发之前执行；同时早于业务控制器。
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE + 100);
        registration.setName("callerAuthenticationFilter");
        return registration;
    }
}
