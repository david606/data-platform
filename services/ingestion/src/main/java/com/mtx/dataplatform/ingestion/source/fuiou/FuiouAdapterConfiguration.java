package com.mtx.dataplatform.ingestion.source.fuiou;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 富友订单/支付推送适配器装配。验签器由 Service 按配置构造，不做成全局 Bean。
 */
@Configuration
@EnableConfigurationProperties(FuiouPaymentProperties.class)
public class FuiouAdapterConfiguration {

    @Bean
    public FuiouOrderPushParser fuiouOrderPushParser(ObjectMapper objectMapper) {
        return new FuiouOrderPushParser(objectMapper);
    }

    @Bean
    public FuiouEventMapper fuiouEventMapper(ObjectMapper objectMapper) {
        return new FuiouEventMapper(objectMapper);
    }

    @Bean
    public FuiouPaymentPushParser fuiouPaymentPushParser(ObjectMapper objectMapper) {
        return new FuiouPaymentPushParser(objectMapper);
    }

    @Bean
    public FuiouPaymentEventMapper fuiouPaymentEventMapper(ObjectMapper objectMapper) {
        return new FuiouPaymentEventMapper(objectMapper);
    }
}
