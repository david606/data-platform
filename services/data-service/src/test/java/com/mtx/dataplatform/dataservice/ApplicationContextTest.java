package com.mtx.dataplatform.dataservice;

import com.mtx.dataplatform.dataservice.queryexecution.reader.PhysicalReaderRegistry;
import com.mtx.dataplatform.dataservice.queryexecution.reader.RoutedPhysicalReader;
import com.mtx.dataplatform.dataservice.queryexecution.reader.StorageProfileProperties;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.test.context.ActiveProfiles;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * <pre>
 * Data Service 应用上下文测试
 * 用途：验证服务的 Spring Boot 基础装配和默认存储配置能够正常完成。
 * </pre>
 */
@ActiveProfiles("test")
@SpringBootTest(properties = "spring.cloud.nacos.discovery.enabled=false")
class ApplicationContextTest {

    @Autowired
    private ApplicationContext applicationContext;

    @Autowired
    private StorageProfileProperties storageProfileProperties;

    @Autowired
    private PhysicalReaderRegistry physicalReaderRegistry;

    @Test
    void applicationContextLoads() {
        assertThat(applicationContext).isNotNull();
        assertThat(physicalReaderRegistry).isNotNull();
        // The checked-in default YAML intentionally enables no physical storage adapter.
        assertThat(storageProfileProperties.getStorageProfiles()).isEmpty();
        assertThat(applicationContext.getBeansOfType(RoutedPhysicalReader.class)).isEmpty();
    }
}
