package com.mtx.dataplatform.dataservice;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

/**
 * <pre>
 * Data Service 应用上下文测试
 * 用途：验证服务的 Spring Boot 基础装配能够正常完成。
 * </pre>
 */
@ActiveProfiles("test")
@SpringBootTest(properties = "spring.cloud.nacos.discovery.enabled=false")
class ApplicationContextTest {
    /**

     * <pre>

     * 验证应用上下文启动

     * 用途：确认当前服务的 Spring ApplicationContext 能够完成加载。

     * </pre>

     */

    @Test
    void applicationContextLoads() {
    }
}
