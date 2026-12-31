package com.mtx.dataplatform.taskcontrol.publication;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.taskcontrol.execution.KafkaRecordIdentityResolver;
import com.mtx.dataplatform.taskcontrol.execution.TaskExecutionConsumerRetryService;
import com.mtx.dataplatform.taskcontrol.execution.TaskExecutionDeadLetterService;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.support.Acknowledgment;
import org.springframework.stereotype.Component;

import java.time.Duration;

/**
 * 消费 Publication COMMITTED 事件，按 {@code schemaVersion} 路由到对应的下游建任务服务。
 *
 * <p><b>为什么按版本路由而不是拆新 Topic</b>：事件契约规定 Payload 结构变化新建
 * {@code schemaVersion}、Topic 主版本不变，消费者必须在同一 Topic 内按声明版本分支处理。
 * 因此本消费者同时支持三条链路：</p>
 * <ul>
 *   <li>{@code schemaVersion=1}（{@code odsRowRef} 形态）→ 美团 441 ODS → DWD，行为与验收时完全一致；</li>
 *   <li>{@code schemaVersion=2}（{@code inputManifestRef/Digest} 形态）→ DWS → ADS；</li>
 *   <li>{@code schemaVersion=3}（{@code odsRowRef + inputManifestDigest} 形态）→ DWD → DIM。</li>
 * </ul>
 *
 * <p><b>未知版本不得猜测</b>：既不按已有版本解析，也不静默丢弃；抛异常进入既有重试账本，
 * 重试耗尽后进死信保留原始记录，等待消费者升级或生产者回滚。</p>
 *
 * <p>消费组、重试账本与死信机制对三条链路共用：一条 Kafka 记录只属于一个版本，
 * 因此一次处理只会命中一个下游服务，不会重复确认。</p>
 */
@Component
public class PublicationCommittedKafkaConsumer {

    private static final Logger log = LoggerFactory.getLogger(PublicationCommittedKafkaConsumer.class);

    private static final String DEFAULT_TOPIC = "dp.dataset.publication-committed.v1";
    private static final String DEFAULT_GROUP = "task-control.publication-committed";

    private final ObjectMapper objectMapper;
    private final KafkaRecordIdentityResolver identityResolver;
    private final TaskExecutionConsumerRetryService retryService;
    private final PublicationCommittedService publicationService;
    private final PublicationCommittedDwdDimService dwdDimService;
    private final PublicationCommittedDwsAdsService dwsAdsService;
    private final TaskExecutionDeadLetterService deadLetterService;
    private final String deadLetterTopic;
    private final String leaseOwner;
    private final int maxAttempts;
    private final Duration leaseDuration;

    @Value("${task-control.kafka.publication-committed-listener.group-id:" + DEFAULT_GROUP + "}")
    private String consumerGroup = DEFAULT_GROUP;

    public PublicationCommittedKafkaConsumer(
            ObjectMapper objectMapper,
            KafkaRecordIdentityResolver identityResolver,
            TaskExecutionConsumerRetryService retryService,
            PublicationCommittedService publicationService,
            PublicationCommittedDwdDimService dwdDimService,
            PublicationCommittedDwsAdsService dwsAdsService,
            TaskExecutionDeadLetterService deadLetterService,
            @Value("${task-control.kafka.publication-committed-dlt.topic:"
                    + "dp.dataset.publication-committed-dead-letter.v1}") String deadLetterTopic,
            @Value("${task-control.kafka.consumer-instance-id:${HOSTNAME:task-control}}") String leaseOwner,
            @Value("${task-control.kafka.retry.max-attempts:5}") int maxAttempts,
            @Value("${task-control.kafka.retry.lease-duration:2m}") Duration leaseDuration) {
        this.objectMapper = objectMapper;
        this.identityResolver = identityResolver;
        this.retryService = retryService;
        this.publicationService = publicationService;
        this.dwdDimService = dwdDimService;
        this.dwsAdsService = dwsAdsService;
        this.deadLetterService = deadLetterService;
        this.deadLetterTopic = deadLetterTopic;
        this.leaseOwner = leaseOwner;
        this.maxAttempts = maxAttempts;
        this.leaseDuration = leaseDuration;
        if (maxAttempts < 1 || leaseDuration == null || leaseDuration.isZero() || leaseDuration.isNegative()
                || deadLetterTopic == null || deadLetterTopic.isBlank()) {
            throw new IllegalArgumentException("Invalid publication Kafka retry configuration");
        }
    }

    @KafkaListener(
            topics = "${task-control.kafka.publication-committed-listener.topic:" + DEFAULT_TOPIC + "}",
            groupId = "${task-control.kafka.publication-committed-listener.group-id:" + DEFAULT_GROUP + "}",
            concurrency = "${task-control.kafka.publication-committed-listener.concurrency:3}",
            autoStartup = "${task-control.kafka.publication-committed-listener.auto-startup:true}",
            containerFactory = "kafkaListenerContainerFactory")
    public void consume(ConsumerRecord<String, byte[]> record, Acknowledgment acknowledgment) {
        String eventId = extractEventId(record.value());
        KafkaRecordIdentityResolver.KafkaPhysicalIdentity physical = identityResolver.resolve(record.topic());
        var identity = new TaskExecutionConsumerRetryService.RecordIdentity(
                consumerGroup, physical.clusterId(), physical.topicId(), record.topic(),
                record.partition(), record.offset(), eventId);
        var claim = retryService.claim(identity, leaseOwner, leaseDuration, maxAttempts);

        switch (claim.status()) {
            case "ALREADY_PROCESSED" -> {
                acknowledgment.acknowledge();
                return;
            }
            case "CLAIMED" -> {
                // 业务服务在 Inbox 事务中再次校验 Claim Token。
            }
            case "DLT_PENDING" -> {
                forwardToDeadLetter(record, identity, "PUBLICATION_PROCESSING", "RETRY_EXHAUSTED");
                acknowledgment.acknowledge();
                return;
            }
            case "BUSY", "NOT_DUE" ->
                    throw new IllegalStateException("PUBLICATION_RECORD_" + claim.status());
            default -> throw new IllegalStateException("UNKNOWN_PUBLICATION_RETRY_CLAIM_STATUS");
        }

        try {
            processBySchemaVersion(record, identity, claim.claimToken());
        } catch (RuntimeException exception) {
            String errorCode = safeErrorCode(exception);
            log.warn("Publication committed event processing failed: topic={}, partition={}, offset={}, eventId={}, errorCode={}, exceptionType={}",
                    record.topic(), record.partition(), record.offset(), eventId, errorCode,
                    exception.getClass().getSimpleName(), exception);
            retryService.markRetry(identity, claim.claimToken(), "PUBLICATION_PROCESSING",
                    errorCode, retryDelay(claim.attemptCount()), maxAttempts);
            throw exception;
        }
        acknowledgment.acknowledge();
    }

    /**
     * 按 {@code schemaVersion} 选择下游建任务服务。
     *
     * <p>版本判定先于任何业务解析：无法识别版本时不得按任一形态强行解析。</p>
     */
    private void processBySchemaVersion(
            ConsumerRecord<String, byte[]> record,
            TaskExecutionConsumerRetryService.RecordIdentity identity,
            long claimToken) {
        int schemaVersion = extractSchemaVersion(record.value());
        switch (schemaVersion) {
            case 1 -> publicationService.processClaimed(record.value(), identity, claimToken);
            case 2 -> dwsAdsService.processClaimed(record.value(), identity, claimToken);
            case 3 -> dwdDimService.processClaimed(record.value(), identity, claimToken);
            default -> throw new IllegalStateException("PUBLICATION_SCHEMA_VERSION_UNSUPPORTED");
        }
    }

    private int extractSchemaVersion(byte[] value) {
        if (value == null || value.length == 0) {
            throw new IllegalArgumentException("event body is required");
        }
        try {
            JsonNode root = objectMapper.readTree(value);
            JsonNode version = root == null ? null : root.get("schemaVersion");
            if (version == null || !version.isIntegralNumber() || !version.canConvertToInt()) {
                throw new IllegalArgumentException("PUBLICATION_EVENT_SCHEMA_VERSION_MISSING");
            }
            return version.asInt();
        } catch (IllegalArgumentException exception) {
            throw exception;
        } catch (Exception exception) {
            throw new IllegalArgumentException("PUBLICATION_EVENT_INVALID_JSON", exception);
        }
    }

    private void forwardToDeadLetter(
            ConsumerRecord<String, byte[]> record,
            TaskExecutionConsumerRetryService.RecordIdentity identity,
            String failureCategory,
            String errorCode) {
        if (!deadLetterService.forward(record, identity, failureCategory, errorCode, deadLetterTopic)) {
            throw new IllegalStateException("PUBLICATION_DLT_FORWARDING_CLAIM_BUSY");
        }
    }

    private String extractEventId(byte[] value) {
        if (value == null || value.length == 0) {
            return null;
        }
        try {
            JsonNode root = objectMapper.readTree(value);
            JsonNode id = root == null ? null : root.get("eventId");
            if (id != null && id.isTextual() && !id.asText().isBlank() && id.asText().length() <= 64) {
                return id.asText();
            }
        } catch (Exception ignored) {
            // 非法 JSON 仍按 Kafka 物理身份进入 Retry Ledger。
        }
        return null;
    }

    private static String safeErrorCode(Throwable throwable) {
        String message = throwable.getMessage();
        if (message != null && message.matches("[A-Z][A-Z0-9_.-]{0,127}")) {
            return message;
        }
        return throwable instanceof IllegalArgumentException
                ? "INVALID_PUBLICATION_EVENT" : "PUBLICATION_PROCESSING_ERROR";
    }

    private static Duration retryDelay(int attempt) {
        long seconds = Math.min(30L, 1L << Math.min(5, Math.max(0, attempt - 1)));
        return Duration.ofSeconds(seconds);
    }
}
