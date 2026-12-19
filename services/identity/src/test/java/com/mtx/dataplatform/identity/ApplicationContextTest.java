package com.mtx.dataplatform.identity;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;

/**
 * Identity 应用上下文测试。
 * 使用隔离的内存数据库验证应用装配，不连接开发机或共享 MySQL。
 * Flyway 的 MySQL 迁移由后续专门的数据库集成测试验证。
 */
@SpringBootTest(properties = {
        "spring.cloud.nacos.discovery.enabled=false",
        "spring.datasource.url=jdbc:h2:mem:identity_context;MODE=MySQL;DB_CLOSE_DELAY=-1",
        "spring.datasource.username=sa",
        "spring.datasource.password=",
        "spring.flyway.enabled=false",
        "identity.security.enabled=false"
})
class ApplicationContextTest {

    @Test
    void applicationContextLoads() {
    }
}
