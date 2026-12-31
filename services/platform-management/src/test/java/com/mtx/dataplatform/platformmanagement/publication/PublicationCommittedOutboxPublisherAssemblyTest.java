package com.mtx.dataplatform.platformmanagement.publication;

import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.kafka.autoconfigure.KafkaAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 复现 {@code @ConditionalOnBean(KafkaTemplate)} 相对 Kafka 自动配置求值过早，
 * 并锁定生产 Publisher 不再使用该门控。
 */
class PublicationCommittedOutboxPublisherAssemblyTest {

    @Test
    void scannedConditionalOnBeanMissesKafkaTemplateFromAutoConfiguration() {
        new ApplicationContextRunner()
                .withUserConfiguration(ScannedConditionalOnBeanConfig.class)
                .withConfiguration(AutoConfigurations.of(KafkaAutoConfiguration.class))
                .withPropertyValues("spring.kafka.bootstrap-servers=127.0.0.1:19092")
                .run(context -> {
                    assertThat(context).hasSingleBean(KafkaTemplate.class);
                    assertThat(context).doesNotHaveBean(GatedByKafkaTemplate.class);
                });
    }

    @Test
    void productionPublisherIsAlwaysRegisteredComponentWithoutKafkaBeanGate() {
        assertThat(PublicationCommittedOutboxPublisher.class.isAnnotationPresent(Component.class)).isTrue();
        assertThat(PublicationCommittedOutboxPublisher.class.isAnnotationPresent(ConditionalOnBean.class)).isFalse();
        assertThat(PublicationCommittedOutboxPublisher.class.isAnnotationPresent(ConditionalOnProperty.class))
                .isFalse();
    }

    @Configuration
    static class ScannedConditionalOnBeanConfig {
        @Bean
        @ConditionalOnBean(KafkaTemplate.class)
        GatedByKafkaTemplate gatedByKafkaTemplate() {
            return new GatedByKafkaTemplate();
        }
    }

    static class GatedByKafkaTemplate {
    }
}
