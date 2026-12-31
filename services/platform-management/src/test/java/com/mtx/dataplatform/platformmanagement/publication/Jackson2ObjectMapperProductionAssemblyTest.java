package com.mtx.dataplatform.platformmanagement.publication;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.mtx.dataplatform.contracts.PlatformEventEnvelope;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.jackson2.autoconfigure.Jackson2AutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 生产自动配置下的 Jackson 2 ObjectMapper 装配与 Publication 事件时间字段序列化。
 * 不导入 {@code JacksonObjectMapperTestConfiguration}。
 */
@SuppressWarnings("deprecation")
class Jackson2ObjectMapperProductionAssemblyTest {

    private static final Instant OCCURRED_AT = Instant.parse("2026-12-31T01:00:00Z");
    private static final Instant CREATED_AT = Instant.parse("2026-12-31T01:00:01Z");

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(Jackson2AutoConfiguration.class));

    @Test
    void productionAutoConfigProvidesFasterxmlObjectMapperFromJackson2() {
        runner.run(context -> {
            assertThat(context).hasSingleBean(ObjectMapper.class);
            ObjectMapper mapper = context.getBean(ObjectMapper.class);
            assertThat(mapper.getClass().getName()).isEqualTo("com.fasterxml.jackson.databind.ObjectMapper");
            BeanDefinition definition = context.getBeanFactory().getBeanDefinition("jackson2ObjectMapper");
            assertThat(definition.getFactoryMethodName()).isEqualTo("jackson2ObjectMapper");
            assertThat(definition.getResourceDescription()).contains("Jackson2AutoConfiguration");
            assertThat(mapper.isEnabled(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)).isFalse();
        });
    }

    @Test
    void publicationEnvelopeTimesSerializeAsIso8601NotNumericTimestamps() {
        runner.run(context -> {
            ObjectMapper productionMapper = context.getBean(ObjectMapper.class);
            String productionJson = productionMapper.writeValueAsString(sampleEnvelope());
            assertThat(productionJson).contains("\"occurredAt\":\"2026-12-31T01:00:00Z\"");
            assertThat(productionJson).contains("\"createdAt\":\"2026-12-31T01:00:01Z\"");

            ObjectMapper rawJavaTimeMapper = new ObjectMapper().registerModule(new JavaTimeModule());
            String rawJson = rawJavaTimeMapper.writeValueAsString(sampleEnvelope());
            assertThat(rawJavaTimeMapper.isEnabled(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)).isTrue();
            assertThat(rawJson).doesNotContain("2026-12-31T01:00:00Z");
            assertThat(rawJson).contains("\"occurredAt\":");
        });
    }

    private static PlatformEventEnvelope<Map<String, Object>> sampleEnvelope() {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("publicationId", "mt-dwd-publication-001");
        payload.put("datasetId", "dataset.example.meituan-order");
        payload.put("datasetVersionId", "version-meituan-ods-001");
        payload.put("odsRowRef", "ods-row://ods_meituan_order/task-ods-1/attempt-ods-1/1/1");
        return new PlatformEventEnvelope<>(
                "11111111-1111-1111-1111-111111111111",
                MeituanOdsDwdTriggerOutboxWriter.EVENT_TYPE,
                1,
                OCCURRED_AT,
                CREATED_AT,
                "platform-management",
                "publication/mt-dwd-publication-001",
                "mt-dwd-publication-001",
                null,
                payload);
    }
}
