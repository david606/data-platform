package com.mtx.dataplatform.platformmanagement.publication.validation;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 管理 Validation Run 租约心跳线程池。
 * 多线程池避免单个慢续租阻塞所有 Run；线程数可配置且由 Spring 统一关闭。
 */
@Configuration
public class ValidationHeartbeatConfiguration {

    @Bean(name = "validationHeartbeatExecutor", destroyMethod = "shutdown")
    ScheduledThreadPoolExecutor validationHeartbeatExecutor(
            @Value("${platform.publication.validation.heartbeat-pool-size:4}") int poolSize
    ) {
        if (poolSize < 1 || poolSize > 64) {
            throw new IllegalArgumentException("validation heartbeat pool size must be between 1 and 64");
        }
        AtomicInteger sequence = new AtomicInteger();
        ThreadFactory factory = task -> {
            Thread thread = new Thread(task,
                    "validation-run-lease-heartbeat-" + sequence.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        };
        ScheduledThreadPoolExecutor executor = new ScheduledThreadPoolExecutor(poolSize, factory);
        executor.setRemoveOnCancelPolicy(true);
        executor.setExecuteExistingDelayedTasksAfterShutdownPolicy(false);
        executor.setContinueExistingPeriodicTasksAfterShutdownPolicy(false);
        return executor;
    }
}
