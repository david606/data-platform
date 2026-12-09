package com.mtx.dataplatform.workerruntime;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * <pre>
 * Worker Runtime 启动入口
 * 用途：启动执行模拟服务并启用 Outbox 定时发布调度。
 * 1. Worker Runtime 负责执行结果事实和 Outbox，不拥有 Task 状态或 Dataset 发布权。
 * 2. Outbox 发布由独立组件完成，业务请求提交不依赖同步 Kafka 发送成功。
 * </pre>
 */
@SpringBootApplication
@EnableScheduling
public class Application {
    /**
     * <pre>
     * 启动 Worker Runtime Spring Boot 应用。
     * </pre>
     */
    public static void main(String[] args) {
        SpringApplication.run(Application.class, args);
    }
}
