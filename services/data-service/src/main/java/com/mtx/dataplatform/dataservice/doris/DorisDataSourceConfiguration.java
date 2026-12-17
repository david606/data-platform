package com.mtx.dataplatform.dataservice.doris;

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
 * Data Service 自己的 Doris 连接池。
 *
 * <p>启用第二个 DataSource 后显式重建 Primary MySQL DataSource，确保 Flyway 和事务管理器
 * 仍绑定 data_service_db。Doris 连接池不参与 MySQL 事务或 Flyway。</p>
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties({DorisProperties.class, DataSourceProperties.class})
@ConditionalOnProperty(prefix = "platform.doris", name = "enabled", havingValue = "true")
public class DorisDataSourceConfiguration {

    private static final Logger log = LoggerFactory.getLogger(DorisDataSourceConfiguration.class);
    private static final int MAX_POOL_SIZE = 2;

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
        pool.setPoolName("data-service-doris");
        pool.setMaximumPoolSize(MAX_POOL_SIZE);
        pool.setMinimumIdle(0);
        // 连接在首次读取时才建立，避免 Doris 不可用阻断 Data Service 的元数据库启动。
        pool.setInitializationFailTimeout(-1);
        pool.setConnectionTimeout(configured.getConnectionTimeout().toMillis());
        log.info("Data Service Doris 连接池已创建，数据库={}，connectionTimeout={}ms",
                DorisJdbcUrls.requirePocDatabase(configured.getUrl()), pool.getConnectionTimeout());
        return pool;
    }
}
