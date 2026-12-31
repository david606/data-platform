package com.mtx.dataplatform.platformmanagement.publication;

import com.mtx.dataplatform.contracts.EventPayloadSchemaRegistry;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.header.internals.RecordHeader;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.TimeUnit;

/**
 * 投递已提交的 Publication COMMITTED Outbox。Broker 确认后才标记 PUBLISHED。
 * 与接入 Outbox 相同：始终注册为组件，由 enabled 在调度入口短路。
 * 禁止在本类上使用 {@code @ConditionalOnBean(KafkaTemplate.class)}：组件扫描求值早于
 * Kafka 自动配置，会导致生产环境根本不装配 Publisher。
 */
@Component
public class PublicationCommittedOutboxPublisher {

    private final PublicationCommittedOutboxStore store;
    private final KafkaTemplate<String, byte[]> kafka;
    private final EventPayloadSchemaRegistry schemaRegistry;
    private final boolean enabled;
    private final Duration leaseDuration;
    private final Duration sendTimeout;
    private final int batchSize;
    private final String topic;

    public PublicationCommittedOutboxPublisher(
            PublicationCommittedOutboxStore store,
            KafkaTemplate<String, byte[]> kafka,
            EventPayloadSchemaRegistry schemaRegistry,
            @Value("${platform.publication.committed-outbox.publisher.enabled:true}") boolean enabled,
            @Value("${platform.publication.committed-outbox.publisher.lease-duration:30s}") Duration leaseDuration,
            @Value("${platform.publication.committed-outbox.publisher.send-timeout:10s}") Duration sendTimeout,
            @Value("${platform.publication.committed-outbox.publisher.batch-size:20}") int batchSize,
            @Value("${platform.publication.committed-outbox.topic:"
                    + MeituanOdsDwdTriggerOutboxWriter.DEFAULT_TOPIC + "}") String topic) {
        this.store = store;
        this.kafka = kafka;
        this.schemaRegistry = schemaRegistry;
        this.enabled = enabled;
        this.leaseDuration = leaseDuration;
        this.sendTimeout = sendTimeout;
        this.batchSize = batchSize;
        this.topic = topic;
        if (batchSize < 1) {
            throw new IllegalArgumentException("PUBLICATION_OUTBOX_BATCH_SIZE_INVALID");
        }
    }

    @Scheduled(fixedDelayString = "${platform.publication.committed-outbox.publisher.poll-delay:1000}")
    public void publishPending() {
        if (!enabled) {
            return;
        }
        for (int i = 0; i < batchSize; i++) {
            PublicationCommittedOutboxStore.Claim claim = store.claimNext(leaseDuration);
            if (claim == null) {
                return;
            }
            try {
                EventPayloadSchemaRegistry.ValidatedEvent event = schemaRegistry.validate(claim.eventPayload());
                validateRoute(claim, event);
                ProducerRecord<String, byte[]> record = new ProducerRecord<>(
                        claim.topic(), claim.kafkaKey(),
                        claim.eventPayload().getBytes(StandardCharsets.UTF_8));
                add(record, "eventId", event.eventId());
                add(record, "eventType", event.eventType());
                add(record, "schemaVersion", Integer.toString(event.schemaVersion()));
                add(record, "correlationId", event.correlationId());
                add(record, "content-type", "application/json; charset=utf-8");
                var metadata = kafka.send(record).get(sendTimeout.toMillis(), TimeUnit.MILLISECONDS)
                        .getRecordMetadata();
                store.markPublished(claim, metadata.partition(), metadata.offset());
            } catch (EventPayloadSchemaRegistry.ContractValidationException exception) {
                store.markQuarantined(claim, exception.errorCode());
            } catch (Exception exception) {
                store.markRetry(claim, safeErrorCode(exception));
            }
        }
    }

    private void validateRoute(
            PublicationCommittedOutboxStore.Claim claim,
            EventPayloadSchemaRegistry.ValidatedEvent event) {
        if (!MeituanOdsDwdTriggerOutboxWriter.EVENT_TYPE.equals(event.eventType())
                || !topic.equals(claim.topic())
                || !claim.eventId().equals(event.eventId())
                || !claim.correlationId().equals(event.correlationId())
                || !claim.kafkaKey().equals(event.payload().path("publicationId").asText())
                || !("publication/" + claim.kafkaKey()).equals(event.subject())) {
            throw new EventPayloadSchemaRegistry.ContractValidationException(
                    "PUBLICATION_OUTBOX_IDENTITY_OR_ROUTE_MISMATCH");
        }
    }

    private static void add(ProducerRecord<String, byte[]> record, String name, String value) {
        record.headers().add(new RecordHeader(name, value.getBytes(StandardCharsets.UTF_8)));
    }

    private static String safeErrorCode(Exception exception) {
        Throwable cause = exception;
        while (cause.getCause() != null) {
            cause = cause.getCause();
        }
        String name = cause.getClass().getSimpleName().toUpperCase();
        return name.matches("[A-Z][A-Z0-9_]{0,127}") ? name : "KAFKA_PUBLISH_FAILED";
    }
}
