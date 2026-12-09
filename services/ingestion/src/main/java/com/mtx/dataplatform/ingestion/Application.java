package com.mtx.dataplatform.ingestion;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
@SpringBootApplication
/**
 * <pre>
 * Ingestion 服务启动入口
 * 用途：启动数据接入服务；当前工程骨架只建立应用入口，不代表外部平台接入链路已实现。
 * </pre>
 */
public class Application {
    /**
     * <pre>
     * 启动 Spring Boot 应用
     * 用途：装配当前服务的 Spring 容器并启动服务生命周期。
     * </pre>
     */
    public static void main(String[] args) { SpringApplication.run(Application.class, args); }
}
