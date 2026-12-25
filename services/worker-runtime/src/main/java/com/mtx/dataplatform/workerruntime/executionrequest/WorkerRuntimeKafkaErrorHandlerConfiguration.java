package com.mtx.dataplatform.workerruntime.executionrequest;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.listener.CommonErrorHandler;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.util.backoff.FixedBackOff;

/**
 * 让短暂性的执行请求失败保持可重试，而不是让监听容器按有限的默认恢复策略跳过并提交消息。
 * 确定性的契约校验失败由监听器自身隔离并确认；本处理器只处理从监听器逃逸出来的失败。
 *
 * 重试次数刻意设为不限制。重试延迟是一项运维设置，不是事件契约决策；
 * 在 ADR-0003 仍处于 Proposed 状态期间，它可以按部署环境调整。
 */
@Configuration
public class WorkerRuntimeKafkaErrorHandlerConfiguration {
    @Bean
    CommonErrorHandler workerRuntimeCommonErrorHandler(
            @Value("${worker-runtime.kafka.consumer.retry-backoff-ms:1000}") long retryBackoffMs) {
        if (retryBackoffMs < 0) {
            throw new IllegalArgumentException("WORKER_RUNTIME_KAFKA_RETRY_BACKOFF_INVALID");
        }
        var handler = new DefaultErrorHandler(
                new FixedBackOff(retryBackoffMs, FixedBackOff.UNLIMITED_ATTEMPTS));
        handler.setAckAfterHandle(false);
        handler.setCommitRecovered(false);
        return handler;
    }
}
