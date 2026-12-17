package com.mtx.dataplatform.pipeline;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

/** 验证 Pipeline 的 Spring、MySQL 和 Flyway 基础装配。 */
@ActiveProfiles("test")
@SpringBootTest(properties = "spring.cloud.nacos.discovery.enabled=false")
class ApplicationContextTest {
    @Test
    void applicationContextLoads() {
    }
}