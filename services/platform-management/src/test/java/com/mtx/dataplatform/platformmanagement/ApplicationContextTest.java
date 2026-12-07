package com.mtx.dataplatform.platformmanagement;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(properties = "spring.cloud.nacos.discovery.enabled=false")
class ApplicationContextTest {
    @Test
    void applicationContextLoads() {
    }
}
