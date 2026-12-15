package com.mtx.dataplatform.platformmanagement.doris;

import com.zaxxer.hikari.HikariDataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.flyway.autoconfigure.FlywayDataSource;
import org.springframework.boot.jdbc.DataSourceBuilder;
import org.springframework.boot.jdbc.autoconfigure.DataSourceProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;

import javax.sql.DataSource;

/**
 * Platform Management 自己的 Doris 连接池。只在 platform.doris.enabled=true 时注册。
 * 出现第二个 DataSource 后，Spring Boot 不再自动创建 MySQL DataSource。
 * 因此这里仍按 spring.datasource 重建 MySQL，并保持它为 Primary 和 Flyway 数据源。
 * Doris 连接池不参与事务管理和 migration。
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties({DorisProperties.class, DataSourceProperties.class})
@ConditionalOnProperty(prefix = "platform.doris", name = "enabled", havingValue = "true")
public class DorisDataSourceConfiguration {

    private static final Logger log = LoggerFactory.getLogger(DorisDataSourceConfiguration.class);
    private static final int MAX_POOL_SIZE = 2;

    /**
     * 元数据库连接。参数只来自 spring.datasource，不读取 Doris 的 URL 或密码。
     */
    @Bean
    @Primary
    @FlywayDataSource
    @ConfigurationProperties(prefix = "spring.datasource.hikari")
    public HikariDataSource dataSource(DataSourceProperties properties) {
        HikariDataSource dataSource = properties.initializeDataSourceBuilder()
                .type(HikariDataSource.class)
                .build();
        if (properties.getName() != null && !properties.getName().isBlank()) {
            dataSource.setPoolName(properties.getName());
        }
        return dataSource;
    }

    /**
     * 独立连接池。initializationFailTimeout 为 -1，创建 Bean 时不向 Doris 建立物理连接。
     */
    @Bean(name = "dorisDataSource", destroyMethod = "close")
    public DataSource dorisDataSource(DorisProperties properties) {
        properties.requireReady();
        DorisProperties.Datasource configured = properties.getDatasource();
        String password = configured.getPassword() == null ? "" : configured.getPassword();
        HikariDataSource pool = DataSourceBuilder.create()
                .type(HikariDataSource.class)
                .driverClassName("com.mysql.cj.jdbc.Driver")
                .url(configured.getUrl())
                .username(configured.getUsername())
                .password(password)
                .build();
        pool.setPoolName("doris");
        pool.setMaximumPoolSize(MAX_POOL_SIZE);
        pool.setMinimumIdle(0);
        pool.setInitializationFailTimeout(-1);
        pool.setConnectionTimeout(configured.getConnectionTimeout().toMillis());
        log.info("Doris 连接池已创建，数据库={}", DorisJdbcUrls.requirePocDatabase(configured.getUrl()));
        return pool;
    }
}
