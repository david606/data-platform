package com.mtx.dataplatform.taskcontrol.ingestion;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.taskcontrol.execution.KafkaRecordIdentityResolver;
import com.mtx.dataplatform.taskcontrol.execution.TaskExecutionConsumerRetryService;
import com.mtx.dataplatform.taskcontrol.execution.TaskExecutionDeadLetterService;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.kafka.support.Acknowledgment;

import java.nio.charset.StandardCharsets;
import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class IngestionRecordAcceptedKafkaConsumerTest {

    private KafkaRecordIdentityResolver identityResolver;
    private TaskExecutionConsumerRetryService retryService;
    private IngestionRecordAcceptedService ingestionService;
    private TaskExecutionDeadLetterService deadLetterService;
    private Acknowledgment acknowledgment;
    private IngestionRecordAcceptedKafkaConsumer consumer;

    @BeforeEach
    void setUp() {
        identityResolver = mock(KafkaRecordIdentityResolver.class);
        retryService = mock(TaskExecutionConsumerRetryService.class);
        ingestionService = mock(IngestionRecordAcceptedService.class);
        deadLetterService = mock(TaskExecutionDeadLetterService.class);
        acknowledgment = mock(Acknowledgment.class);
        consumer = new IngestionRecordAcceptedKafkaConsumer(new ObjectMapper(), identityResolver,
                retryService, ingestionService, deadLetterService,
                "dp.ingestion.record-accepted-dead-letter.v1",
                "test-consumer", 5, Duration.ofMinutes(2));
    }

    @Test
    void commitsClaimedIngestionProcessingBeforeAcknowledgingOffset() {
        String eventId = "9f3d3e1a-8a53-4e6b-9a8e-cc1f2a8e4a01";
        byte[] bytes = ("{\"eventId\":\"" + eventId + "\"}").getBytes(StandardCharsets.UTF_8);
        var record = new ConsumerRecord<String, byte[]>("dp.ingestion.record-accepted.v1", 1, 23L, null, bytes);
        var physical = new KafkaRecordIdentityResolver.KafkaPhysicalIdentity("cluster-id", "topic-id");
        var identity = new TaskExecutionConsumerRetryService.RecordIdentity(
                "task-control.ingestion-record-accepted", "cluster-id", "topic-id",
                record.topic(), 1, 23L, eventId);
        when(identityResolver.resolve(record.topic())).thenReturn(physical);
        when(retryService.claim(eq(identity), eq("test-consumer"), any(), eq(5)))
                .thenReturn(new TaskExecutionConsumerRetryService.ClaimDecision("CLAIMED", 7L, 2));

        consumer.consume(record, acknowledgment);

        verify(ingestionService).processClaimed(bytes, identity, 7L);
        verify(acknowledgment).acknowledge();
        verify(retryService, never()).markRetry(any(), anyLong(), anyString(), anyString(), any(), anyInt());
    }

    @Test
    void acknowledgesAlreadyProcessedPhysicalRecordWithoutRecreatingTask() {
        byte[] bytes = "{\"eventId\":\"9f3d3e1a-8a53-4e6b-9a8e-cc1f2a8e4a01\"}"
                .getBytes(StandardCharsets.UTF_8);
        var record = new ConsumerRecord<String, byte[]>("dp.ingestion.record-accepted.v1", 0, 9L, null, bytes);
        when(identityResolver.resolve(record.topic())).thenReturn(
                new KafkaRecordIdentityResolver.KafkaPhysicalIdentity("cluster-id", "topic-id"));
        when(retryService.claim(any(), eq("test-consumer"), any(), eq(5)))
                .thenReturn(new TaskExecutionConsumerRetryService.ClaimDecision("ALREADY_PROCESSED", 3L, 1));

        consumer.consume(record, acknowledgment);

        verify(acknowledgment).acknowledge();
        verifyNoInteractions(ingestionService);
    }

    @Test
    void recordsRetryAndLeavesOffsetUnacknowledgedWhenBusinessProcessingFails() {
        String eventId = "9f3d3e1a-8a53-4e6b-9a8e-cc1f2a8e4a01";
        byte[] bytes = ("{\"eventId\":\"" + eventId + "\"}").getBytes(StandardCharsets.UTF_8);
        var record = new ConsumerRecord<String, byte[]>("dp.ingestion.record-accepted.v1", 0, 10L, null, bytes);
        var physical = new KafkaRecordIdentityResolver.KafkaPhysicalIdentity("cluster-id", "topic-id");
        var identity = new TaskExecutionConsumerRetryService.RecordIdentity(
                "task-control.ingestion-record-accepted", "cluster-id", "topic-id",
                record.topic(), 0, 10L, eventId);
        when(identityResolver.resolve(record.topic())).thenReturn(physical);
        when(retryService.claim(eq(identity), eq("test-consumer"), any(), eq(5)))
                .thenReturn(new TaskExecutionConsumerRetryService.ClaimDecision("CLAIMED", 4L, 2));
        doThrow(new IllegalStateException("PIPELINE_VERSION_NOT_PUBLISHED"))
                .when(ingestionService).processClaimed(bytes, identity, 4L);

        assertThatThrownBy(() -> consumer.consume(record, acknowledgment))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("PIPELINE_VERSION_NOT_PUBLISHED");

        verify(retryService).markRetry(eq(identity), eq(4L), eq("INGESTION_PROCESSING"),
                eq("PIPELINE_VERSION_NOT_PUBLISHED"), eq(Duration.ofSeconds(2)), eq(5));
        verify(acknowledgment, never()).acknowledge();
    }

    @Test
    void forwardsExhaustedIngestionRecordToDedicatedDltBeforeAcknowledging() {
        String eventId = "9f3d3e1a-8a53-4e6b-9a8e-cc1f2a8e4a01";
        byte[] bytes = ("{\"eventId\":\"" + eventId + "\"}").getBytes(StandardCharsets.UTF_8);
        var record = new ConsumerRecord<String, byte[]>("dp.ingestion.record-accepted.v1", 0, 31L, null, bytes);
        var physical = new KafkaRecordIdentityResolver.KafkaPhysicalIdentity("cluster-id", "topic-id");
        var identity = new TaskExecutionConsumerRetryService.RecordIdentity(
                "task-control.ingestion-record-accepted", "cluster-id", "topic-id",
                record.topic(), 0, 31L, eventId);
        when(identityResolver.resolve(record.topic())).thenReturn(physical);
        when(retryService.claim(eq(identity), eq("test-consumer"), any(), eq(5)))
                .thenReturn(new TaskExecutionConsumerRetryService.ClaimDecision("DLT_PENDING", 5L, 5));
        when(deadLetterService.forward(record, identity, "INGESTION_PROCESSING",
                "RETRY_EXHAUSTED", "dp.ingestion.record-accepted-dead-letter.v1")).thenReturn(true);

        consumer.consume(record, acknowledgment);

        verify(deadLetterService).forward(record, identity, "INGESTION_PROCESSING",
                "RETRY_EXHAUSTED", "dp.ingestion.record-accepted-dead-letter.v1");
        verify(acknowledgment).acknowledge();
        verifyNoInteractions(ingestionService);
    }

    @Test
    void doesNotAcknowledgeWhenIngestionDltForwardingIsBusy() {
        byte[] bytes = "{".getBytes(StandardCharsets.UTF_8);
        var record = new ConsumerRecord<String, byte[]>("dp.ingestion.record-accepted.v1", 0, 32L, null, bytes);
        var physical = new KafkaRecordIdentityResolver.KafkaPhysicalIdentity("cluster-id", "topic-id");
        var identity = new TaskExecutionConsumerRetryService.RecordIdentity(
                "task-control.ingestion-record-accepted", "cluster-id", "topic-id",
                record.topic(), 0, 32L, null);
        when(identityResolver.resolve(record.topic())).thenReturn(physical);
        when(retryService.claim(eq(identity), eq("test-consumer"), any(), eq(5)))
                .thenReturn(new TaskExecutionConsumerRetryService.ClaimDecision("DLT_PENDING", 5L, 5));
        when(deadLetterService.forward(record, identity, "INGESTION_PROCESSING",
                "RETRY_EXHAUSTED", "dp.ingestion.record-accepted-dead-letter.v1")).thenReturn(false);

        assertThatThrownBy(() -> consumer.consume(record, acknowledgment))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("INGESTION_DLT_FORWARDING_CLAIM_BUSY");

        verify(acknowledgment, never()).acknowledge();
        verifyNoInteractions(ingestionService);
    }

    @Test
    void doesNotAcknowledgeWhenIngestionDltBrokerConfirmationFails() {
        byte[] bytes = "{".getBytes(StandardCharsets.UTF_8);
        var record = new ConsumerRecord<String, byte[]>("dp.ingestion.record-accepted.v1", 0, 33L, null, bytes);
        var physical = new KafkaRecordIdentityResolver.KafkaPhysicalIdentity("cluster-id", "topic-id");
        var identity = new TaskExecutionConsumerRetryService.RecordIdentity(
                "task-control.ingestion-record-accepted", "cluster-id", "topic-id",
                record.topic(), 0, 33L, null);
        when(identityResolver.resolve(record.topic())).thenReturn(physical);
        when(retryService.claim(eq(identity), eq("test-consumer"), any(), eq(5)))
                .thenReturn(new TaskExecutionConsumerRetryService.ClaimDecision("DLT_PENDING", 5L, 5));
        when(deadLetterService.forward(record, identity, "INGESTION_PROCESSING",
                "RETRY_EXHAUSTED", "dp.ingestion.record-accepted-dead-letter.v1"))
                .thenThrow(new IllegalStateException("DLT_BROKER_CONFIRMATION_FAILED"));

        assertThatThrownBy(() -> consumer.consume(record, acknowledgment))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("DLT_BROKER_CONFIRMATION_FAILED");

        verify(acknowledgment, never()).acknowledge();
        verifyNoInteractions(ingestionService);
    }

    @Test
    void malformedJsonStillUsesPhysicalRecordIdentityForRetryLedger() {
        byte[] bytes = "{".getBytes(StandardCharsets.UTF_8);
        var record = new ConsumerRecord<String, byte[]>("dp.ingestion.record-accepted.v1", 0, 11L, null, bytes);
        var physical = new KafkaRecordIdentityResolver.KafkaPhysicalIdentity("cluster-id", "topic-id");
        var identity = new TaskExecutionConsumerRetryService.RecordIdentity(
                "task-control.ingestion-record-accepted", "cluster-id", "topic-id",
                record.topic(), 0, 11L, null);
        when(identityResolver.resolve(record.topic())).thenReturn(physical);
        when(retryService.claim(eq(identity), eq("test-consumer"), any(), eq(5)))
                .thenReturn(new TaskExecutionConsumerRetryService.ClaimDecision("CLAIMED", 1L, 1));
        doThrow(new IllegalArgumentException("INGESTION_EVENT_INVALID_JSON"))
                .when(ingestionService).processClaimed(bytes, identity, 1L);

        assertThatThrownBy(() -> consumer.consume(record, acknowledgment))
                .isInstanceOf(IllegalArgumentException.class);

        verify(retryService).markRetry(eq(identity), eq(1L), eq("INGESTION_PROCESSING"),
                eq("INGESTION_EVENT_INVALID_JSON"), eq(Duration.ofSeconds(1)), eq(5));
        verify(acknowledgment, never()).acknowledge();
    }
}
