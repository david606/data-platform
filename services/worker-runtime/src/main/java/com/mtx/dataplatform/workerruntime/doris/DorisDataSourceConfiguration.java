package com.mtx.dataplatform.workerruntime.doris;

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
 * Doris 连接池。只在 platform.doris.enabled=true 时注册，Bean 名称为 dorisDataSource。
 * 此时 Spring Boot 不再自动创建元数据库 DataSource，所以这里按原有 spring.datasource 显式重建 MySQL 连接，
 * 并保持它为 Primary 和 Flyway 数据源，事务管理器仍绑定元数据库。
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties({DorisProperties.class, DataSourceProperties.class})
@ConditionalOnProperty(prefix = "platform.doris", name = "enabled", havingValue = "true")
public class DorisDataSourceConfiguration {

    private static final Logger log = LoggerFactory.getLogger(DorisDataSourceConfiguration.class);
    private static final int MAX_POOL_SIZE = 2;

    /**
     * 元数据库连接。参数仍来自 spring.datasource，不读取 Doris 的 URL 或密码。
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
     * Doris 连接池延迟到第一次取连接时才建立物理连接。
     * 这样启用 Doris 不会在进程启动阶段连向 local 主机，也不会挡住元数据库启动。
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
