package com.mtx.dataplatform.workerruntime.outbox;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.kafka.clients.producer.ProducerRecord;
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
    /** 默认结果 Topic；与平台事件契约一致。 */
    static final String DEFAULT_SUCCEEDED_TOPIC = "dp.task.execution-succeeded.v1";
    static final String DEFAULT_FAILED_TOPIC = "dp.task.execution-failed.v1";
    private static final String CONTENT_TYPE = "application/json";

    private final OutboxStore store;
    private final KafkaTemplate<String, byte[]> kafka;
    private final ObjectMapper objectMapper;
    private final String succeededTopic;
    private final String failedTopic;
    private final boolean enabled;
    private final Duration leaseDuration;
    private final Duration sendTimeout;
    private final int batchSize;

    /**
     * <pre>
     * 构造 Outbox 发布器
     * 用途：注入本地 Outbox 仓库、Kafka Producer、结果 Topic 和轮询/租约参数。
     * </pre>
     *
     * <p>结果 Topic 可配置：默认值与正式契约一致，隔离部署（独立 Topic/消费组）可覆盖，
     * 避免测试或灰度实例把结果投递给正式 Task Control 消费组。</p>
     */
    public OutboxPublisher(OutboxStore store, KafkaTemplate<String, byte[]> kafka,
            ObjectMapper objectMapper,
            @Value("${worker-runtime.outbox.publisher.succeeded-topic:" + DEFAULT_SUCCEEDED_TOPIC + "}")
            String succeededTopic,
            @Value("${worker-runtime.outbox.publisher.failed-topic:" + DEFAULT_FAILED_TOPIC + "}")
            String failedTopic,
            @Value("${worker-runtime.outbox.publisher.enabled:true}") boolean enabled,
            @Value("${worker-runtime.outbox.publisher.lease-duration:30s}") Duration leaseDuration,
            @Value("${worker-runtime.outbox.publisher.send-timeout:10s}") Duration sendTimeout,
            @Value("${worker-runtime.outbox.publisher.batch-size:20}") int batchSize) {
        this.store = store;
        this.kafka = kafka;
        this.objectMapper = objectMapper;
        if (succeededTopic == null || succeededTopic.isBlank() || failedTopic == null || failedTopic.isBlank()) {
            throw new IllegalArgumentException("worker result topics must not be blank");
        }
        this.succeededTopic = succeededTopic;
        this.failedTopic = failedTopic;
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
                    case "task.execution.succeeded" -> succeededTopic;
                    case "task.execution.failed" -> failedTopic;
                    default -> throw new IllegalArgumentException("UNSUPPORTED_OUTBOX_EVENT_TYPE");
                };
                byte[] value = claim.eventPayload().getBytes(StandardCharsets.UTF_8);
                ProducerRecord<String, byte[]> record = new ProducerRecord<>(topic, claim.taskId(), value);
                addStandardHeaders(record, claim);
                RecordMetadata metadata = kafka.send(record)
                        .get(sendTimeout.toMillis(), TimeUnit.MILLISECONDS).getRecordMetadata();
                store.markSent(claim, metadata.partition(), metadata.offset());
            } catch (Exception exception) {
                store.markRetry(claim, safeErrorCode(exception));
            }
        }
    }

    /**
     * 写入已持久化事件的标准 Header。
     * schemaVersion 和 correlationId 没有独立 Outbox 列，只存在于已生成的 JSON 中；此处只读取，不重新序列化。
     */
    private void addStandardHeaders(ProducerRecord<String, byte[]> record, OutboxStore.Claim claim)
            throws Exception {
        requireText(claim.eventId(), "OUTBOX_EVENT_ID_MISSING");
        requireText(claim.eventType(), "OUTBOX_EVENT_TYPE_MISSING");
        JsonNode envelope = objectMapper.readTree(claim.eventPayload());
        String schemaVersion = schemaVersionText(envelope.get("schemaVersion"));
        JsonNode correlationId = envelope.get("correlationId");
        if (correlationId == null || !correlationId.isTextual()) {
            throw new IllegalArgumentException("OUTBOX_CORRELATION_ID_MISSING");
        }
        requireText(correlationId.asText(), "OUTBOX_CORRELATION_ID_MISSING");
        record.headers()
                .add("eventId", claim.eventId().getBytes(StandardCharsets.UTF_8))
                .add("eventType", claim.eventType().getBytes(StandardCharsets.UTF_8))
                .add("schemaVersion", schemaVersion.getBytes(StandardCharsets.UTF_8))
                .add("correlationId", correlationId.asText().getBytes(StandardCharsets.UTF_8))
                .add("content-type", CONTENT_TYPE.getBytes(StandardCharsets.UTF_8));
    }

    private static String schemaVersionText(JsonNode schemaVersion) {
        if (schemaVersion == null || schemaVersion.isNull()) {
            throw new IllegalArgumentException("OUTBOX_SCHEMA_VERSION_MISSING");
        }
        if (!schemaVersion.isNumber()) {
            throw new IllegalArgumentException("OUTBOX_SCHEMA_VERSION_INVALID");
        }
        JsonParser.NumberType numberType = schemaVersion.numberType();
        if (numberType != JsonParser.NumberType.INT
                && numberType != JsonParser.NumberType.LONG
                && numberType != JsonParser.NumberType.BIG_INTEGER) {
            throw new IllegalArgumentException("OUTBOX_SCHEMA_VERSION_INVALID");
        }
        return schemaVersion.bigIntegerValue().toString();
    }

    private static String requireText(String value, String errorCode) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(errorCode);
        }
        return value;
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
