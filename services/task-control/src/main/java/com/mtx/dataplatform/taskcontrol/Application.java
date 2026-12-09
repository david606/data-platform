package com.mtx.dataplatform.taskcontrol;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
/**
 * <pre>
 * Task Control 启动入口
 * 用途：启动 Task Control 服务，承载 Task、Attempt、Fencing Token 和 Accepted Result 的权威状态管理。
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
    public static void main(String[] args) { SpringApplication.run(Application.class, args); }
}
