package com.mtx.dataplatform.workerruntime.executionrequest;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.EventPayloadSchemaRegistry;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Exposes the shared, version-pinned public event schema validator to Worker Runtime. */
@Configuration
public class WorkerRuntimeEventSchemaConfiguration {
    @Bean
    EventPayloadSchemaRegistry eventPayloadSchemaRegistry(ObjectMapper objectMapper) {
        return new EventPayloadSchemaRegistry(objectMapper);
    }
}
