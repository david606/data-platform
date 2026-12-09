package com.mtx.dataplatform.scheduler;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
@SpringBootApplication
/**
 * <pre>
 * Scheduler 服务启动入口
 * 用途：启动任务调度服务；当前工程骨架只建立应用入口，不代表调度执行闭环已实现。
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
