package com.mtx.dataplatform.gateway;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * <pre>
 * Gateway 启动入口
 * 用途：启动平台统一 HTTP Gateway；仅暴露明确配置的公共路由，不转发内部控制接口。
 * </pre>
 */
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
