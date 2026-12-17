package com.mtx.dataplatform.ingestion.event;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.EventPayloadSchemaRegistry;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class IngestionEventSchemaConfiguration {
    @Bean
    EventPayloadSchemaRegistry eventPayloadSchemaRegistry(ObjectMapper objectMapper) {
        return new EventPayloadSchemaRegistry(objectMapper);
    }
}
