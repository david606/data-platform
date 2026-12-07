package com.mtx.dataplatform.httpclient;

import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.web.client.support.RestClientHttpServiceGroupConfigurer;

/**
 * Platform defaults for Spring HTTP Service Clients.
 *
 * <p>HTTP service interfaces remain owned and explicitly registered by each calling service.
 * Spring Boot configures group timeouts through spring.http.serviceclient.* and Spring Cloud
 * LoadBalancer integrates groups that do not specify a fixed base URL.</p>
 */
@AutoConfiguration
@ConditionalOnClass(RestClientHttpServiceGroupConfigurer.class)
public class PlatformHttpClientAutoConfiguration {

    @Bean
    RestClientHttpServiceGroupConfigurer platformCorrelationIdHttpServiceGroupConfigurer(
            CorrelationIdClientHttpRequestInterceptor correlationIdInterceptor) {
        return groups -> groups.forEachClient(
                (group, builder) -> builder.requestInterceptor(correlationIdInterceptor));
    }

    @Bean
    @ConditionalOnMissingBean(CorrelationIdClientHttpRequestInterceptor.class)
    CorrelationIdClientHttpRequestInterceptor correlationIdClientHttpRequestInterceptor() {
        return new CorrelationIdClientHttpRequestInterceptor();
    }
}
