package com.mtx.dataplatform.ingestion;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

/** Verifies that the Ingestion Spring context and its Flyway schema can be initialized. */
@ActiveProfiles("test")
@SpringBootTest(properties = {
        "spring.cloud.nacos.discovery.enabled=false",
        "ingestion.outbox.publisher.enabled=false"
})
class ApplicationContextTest {
    @Test
    void applicationContextLoads() {
    }
}
