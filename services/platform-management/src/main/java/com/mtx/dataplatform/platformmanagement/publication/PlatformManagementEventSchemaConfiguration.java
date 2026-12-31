package com.mtx.dataplatform.platformmanagement.publication;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.EventPayloadSchemaRegistry;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** 与 Ingestion / Task Control 共用同一份事件 Schema 闸门。 */
@Configuration
public class PlatformManagementEventSchemaConfiguration {

    @Bean
    EventPayloadSchemaRegistry eventPayloadSchemaRegistry(ObjectMapper objectMapper) {
        return new EventPayloadSchemaRegistry(objectMapper);
    }
}
