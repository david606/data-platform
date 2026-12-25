package com.mtx.dataplatform.taskcontrol.execution;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.EventPayloadSchemaRegistry;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** 向 Task Control 的各生产方共享这份与框架无关的公共契约校验器。 */
@Configuration
public class TaskControlEventSchemaConfiguration {
    @Bean
    EventPayloadSchemaRegistry eventPayloadSchemaRegistry(ObjectMapper objectMapper) {
        return new EventPayloadSchemaRegistry(objectMapper);
    }
}
