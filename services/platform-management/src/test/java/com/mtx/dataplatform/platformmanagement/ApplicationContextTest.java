package com.mtx.dataplatform.platformmanagement;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest(properties = "spring.cloud.nacos.discovery.enabled=false")
/**
 * <pre>
 * Platform Management Spring 上下文测试
 * 用途：验证服务配置、依赖注入和基础组件能够在测试环境正常启动。
 * 1. 测试环境关闭外部服务发现，避免上下文验证依赖本地 Nacos。
 * 2. 不替代 Publication Control 的数据库集成测试和 HTTP 验收。
 * </pre>
 */
class ApplicationContextTest {
    @Test
    void applicationContextLoads() {
    }
}
