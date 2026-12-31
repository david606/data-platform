package com.mtx.dataplatform.platformmanagement;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * <pre>
 * Platform Management 启动入口
 * 用途：启动平台管理服务，承载 Publication Control 等控制面能力。
 * 1. Publication Control 的权威数据写入保存在本服务控制库。
 * 2. 本服务通过内部集成客户端读取 Task Control 的 Accepted Result，不共享跨服务本地事务。
 * </pre>
 */
@EnableScheduling
@SpringBootApplication
public class Application {
    /**
     * <pre>
     * 启动 Spring Boot 应用
     * 用途：装配当前服务的 Spring 容器并启动服务生命周期。
     * </pre>
     */
    public static void main(String[] args) {
        SpringApplication.run(Application.class, args);
    }
}
