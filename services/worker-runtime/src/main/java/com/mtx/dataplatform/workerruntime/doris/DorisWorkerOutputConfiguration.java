package com.mtx.dataplatform.workerruntime.doris;

import com.mtx.dataplatform.workerruntime.execution.output.DorisOdsOrderWriter;
import com.mtx.dataplatform.workerruntime.execution.output.DorisWorkerOutputWriter;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import javax.sql.DataSource;

/**
 * 只在 Doris 已启用时注册物理 Writer。
 * 所有 Writer 共用既有 dorisDataSource，不创建第二套连接池。
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(prefix = "platform.doris", name = "enabled", havingValue = "true")
public class DorisWorkerOutputConfiguration {

    @Bean
    public DorisWorkerOutputWriter dorisWorkerOutputWriter(
            @Qualifier("dorisDataSource") DataSource dorisDataSource
    ) {
        return new DorisWorkerOutputWriter(dorisDataSource);
    }

    @Bean
    public DorisOdsOrderWriter dorisOdsOrderWriter(
            @Qualifier("dorisDataSource") DataSource dorisDataSource
    ) {
        return new DorisOdsOrderWriter(dorisDataSource);
    }
}
