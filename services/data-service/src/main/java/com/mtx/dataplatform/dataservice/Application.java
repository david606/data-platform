package com.mtx.dataplatform.dataservice;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication
/**
 * <pre>
 * Data Service 启动入口
 * 用途：启动数据读取服务；数据读取应通过 Published Pointer 解析已提交的 Dataset Version。
 * </pre>
 */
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