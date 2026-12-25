package com.mtx.dataplatform.ingestion;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

/** 校验 Ingestion 的 Spring 上下文及其 Flyway Schema 能够完成初始化。 */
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
