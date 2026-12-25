package com.mtx.dataplatform.ingestion;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * Ingestion 服务启动入口。定时调度仅限于持久化 Outbox 的发布；
 * 业务事件处理仍在下游的 Pipeline / Worker Runtime 中完成。
 */
@EnableScheduling
@SpringBootApplication
public class Application {
    public static void main(String[] args) {
        SpringApplication.run(Application.class, args);
    }
}
