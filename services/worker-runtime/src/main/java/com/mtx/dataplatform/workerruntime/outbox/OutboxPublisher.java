package com.mtx.dataplatform.workerruntime.outbox;

import org.apache.kafka.clients.producer.RecordMetadata;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.TimeUnit;

/**
 * <pre>
 * Worker Outbox Kafka 发布器
 * 用途：异步发布 Worker Runtime 已持久化的执行结果事件。
 * 1. 先领取带租约和 Claim Token 的 Outbox 记录，再发送 Kafka。
 * 2. Broker 确认后才标记 SENT；发送确认后进程崩溃可能导致重复发送。
 * 3. 消费端必须按 Event ID 幂等，不能假设 Outbox 到 Kafka 是 exactly-once。
 * 4. 发布失败时记录重试状态，不删除原始 Outbox 事实。
 * </pre>
 */
@Component
public class OutboxPublisher {
    private static final String SUCCEEDED_TOPIC = "dp.task.execution-succeeded.v1";
    private static final String FAILED_TOPIC = "dp.task.execution-failed.v1";

    private final OutboxStore store;
    private final KafkaTemplate<String, byte[]> kafka;
    private final boolean enabled;
    private final Duration leaseDuration;
    private final Duration sendTimeout;
    private final int batchSize;

    /**
     * <pre>
     * 构造 Outbox 发布器
     * 用途：注入本地 Outbox 仓库、Kafka Producer 和轮询/租约参数。
     * </pre>
     */
    public OutboxPublisher(OutboxStore store, KafkaTemplate<String, byte[]> kafka,
            @Value("${worker-runtime.outbox.publisher.enabled:true}") boolean enabled,
            @Value("${worker-runtime.outbox.publisher.lease-duration:30s}") Duration leaseDuration,
            @Value("${worker-runtime.outbox.publisher.send-timeout:10s}") Duration sendTimeout,
            @Value("${worker-runtime.outbox.publisher.batch-size:20}") int batchSize) {
        this.store = store;
        this.kafka = kafka;
        this.enabled = enabled;
        this.leaseDuration = leaseDuration;
        this.sendTimeout = sendTimeout;
        this.batchSize = batchSize;
    }

    /**
     * <pre>
     * 扫描并发布当前可领取的 Outbox 记录
     * 用途：按配置批量领取到期 Outbox 记录，逐条发送 Kafka，并仅在收到 Broker 确认后标记 SENT。
     * 单次最多处理配置的批量数量；每条记录独立领取、发送和确认。
     * </pre>
     */
    @Scheduled(fixedDelayString = "${worker-runtime.outbox.publisher.poll-delay:1000}")
    public void publishPending() {
        if (!enabled) return;
        for (int i = 0; i < batchSize; i++) {
            OutboxStore.Claim claim = store.claimNext(leaseDuration);
            if (claim == null) return;
            try {
                String topic = switch (claim.eventType()) {
                    case "task.execution.succeeded" -> SUCCEEDED_TOPIC;
                    case "task.execution.failed" -> FAILED_TOPIC;
                    default -> throw new IllegalArgumentException("UNSUPPORTED_OUTBOX_EVENT_TYPE");
                };
                RecordMetadata metadata = kafka.send(topic, claim.taskId(),
                        claim.eventPayload().getBytes(StandardCharsets.UTF_8))
                        .get(sendTimeout.toMillis(), TimeUnit.MILLISECONDS).getRecordMetadata();
                store.markSent(claim, metadata.partition(), metadata.offset());
            } catch (Exception exception) {
                store.markRetry(claim, safeErrorCode(exception));
            }
        }
    }

    /**
     * <pre>
     * 提取安全发布错误码
     * 用途：从异常根因提取稳定类型标识，避免将不受控异常消息写入 Outbox 错误字段。
     * </pre>
     */
    private static String safeErrorCode(Exception exception) {
        Throwable cause = exception;
        while (cause.getCause() != null) cause = cause.getCause();
        String name = cause.getClass().getSimpleName().toUpperCase();
        return name.matches("[A-Z][A-Z0-9_]{0,127}") ? name : "KAFKA_PUBLISH_FAILED";
    }
}
