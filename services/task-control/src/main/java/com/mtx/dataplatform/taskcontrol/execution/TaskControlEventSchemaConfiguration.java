package com.mtx.dataplatform.taskcontrol.execution;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.EventPayloadSchemaRegistry;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Shares the framework-neutral public contract validator with Task Control producers. */
@Configuration
public class TaskControlEventSchemaConfiguration {
    @Bean
    EventPayloadSchemaRegistry eventPayloadSchemaRegistry(ObjectMapper objectMapper) {
        return new EventPayloadSchemaRegistry(objectMapper);
    }
}
