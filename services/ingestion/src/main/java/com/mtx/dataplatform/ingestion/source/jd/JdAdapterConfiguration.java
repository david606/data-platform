package com.mtx.dataplatform.ingestion.source.jd;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 京东 newOrder 适配器装配。验签器由 Service 按配置构造，不做成全局 Bean。
 */
@Configuration
public class JdAdapterConfiguration {

    @Bean
    public JdNewOrderParser jdNewOrderParser(ObjectMapper objectMapper) {
        return new JdNewOrderParser(objectMapper);
    }

    @Bean
    public JdEventMapper jdEventMapper(ObjectMapper objectMapper) {
        return new JdEventMapper(objectMapper);
    }
}
