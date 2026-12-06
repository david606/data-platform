package com.mtx.dataplatform.httpclient;

import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.client.support.RestClientHttpServiceGroupConfigurer;

import static org.assertj.core.api.Assertions.assertThat;

class PlatformHttpClientAutoConfigurationTest {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(PlatformHttpClientAutoConfiguration.class));

    @Test
    void createsDefaultCorrelationInterceptorWhenNoCustomBeanExists() {
        contextRunner.run(context -> {
            assertThat(context).hasSingleBean(CorrelationIdClientHttpRequestInterceptor.class);
            assertThat(context).hasSingleBean(RestClientHttpServiceGroupConfigurer.class);
        });
    }

    @Test
    void backsOffWhenApplicationProvidesCustomCorrelationInterceptor() {
        contextRunner.withUserConfiguration(CustomInterceptorConfiguration.class).run(context -> {
            assertThat(context).hasSingleBean(CorrelationIdClientHttpRequestInterceptor.class);
            assertThat(context).hasSingleBean(RestClientHttpServiceGroupConfigurer.class);
            assertThat(context.getBean(CorrelationIdClientHttpRequestInterceptor.class))
                    .isSameAs(context.getBean("customCorrelationIdClientHttpRequestInterceptor"));
        });
    }

    @Configuration(proxyBeanMethods = false)
    static class CustomInterceptorConfiguration {

        @Bean
        CorrelationIdClientHttpRequestInterceptor customCorrelationIdClientHttpRequestInterceptor() {
            return new CorrelationIdClientHttpRequestInterceptor();
        }
    }
}
