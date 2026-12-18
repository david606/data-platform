package com.mtx.dataplatform.taskcontrol.execution;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.kafka.support.Acknowledgment;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.nio.charset.StandardCharsets;
import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * <pre>
 * Task Execution Result Kafka 消费器测试
 * 用途：验证事件封套、Kafka Key、Payload 和源 Offset 确认时机。
 * 1. 非法消息不得进入 Task 状态写入。
 * 2. 成功消费必须等待本地事务提交后确认 Offset。
 * 3. DLT 转发未确认时不得确认源 Offset。
 * </pre>
 */
@ExtendWith(MockitoExtension.class)
class TaskExecutionResultKafkaConsumerTest {

    private static final String TOPIC = "dp.task.execution-succeeded.v1";
    private static final String EVENT_ID = "7e4c9f4a-3e89-4e87-8e35-5e1df5c1b120";

    @Mock
    private KafkaRecordIdentityResolver identityResolver;
    @Mock
    private TaskExecutionConsumerRetryService retryService;
    @Mock
    private TaskExecutionInboxService inboxService;
    @Mock
    private TaskExecutionDeadLetterService deadLetterService;
    @Mock
    private Acknowledgment acknowledgment;

    private TaskExecutionResultKafkaConsumer consumer;

    @BeforeEach
    void setUp() {
        consumer = new TaskExecutionResultKafkaConsumer(new ObjectMapper(), identityResolver,
                retryService, inboxService, deadLetterService,
                "test-consumer", 5, Duration.ofMinutes(2),
                "dp.task.execution-succeeded.v1", "dp.task.execution-failed.v1",
                "task-control.task-execution-results");
    }

    /**


     * <pre>


     * 验证有效成功事件经过 Inbox 后确认 Offset


     * 用途：确认消费者先完成 Inbox 业务处理，再执行手动 Offset 确认。


     * </pre>


     */


    @Test
    void shouldRouteValidSuccessEventAndAcknowledgeOnlyAfterInboxReturns() {
        var physical = new KafkaRecordIdentityResolver.KafkaPhysicalIdentity("cluster-test", "topic-test-id");
        var identity = new TaskExecutionConsumerRetryService.RecordIdentity(
                "task-control.task-execution-results", "cluster-test", "topic-test-id",
                TOPIC, 0, 17L, EVENT_ID);
        when(identityResolver.resolve(TOPIC)).thenReturn(physical);
        when(retryService.claim(eq(identity), eq("test-consumer"), any(), eq(5)))
                .thenReturn(new TaskExecutionConsumerRetryService.ClaimDecision("CLAIMED", 1L, 1));
        when(inboxService.processClaimed(eq(EVENT_ID), eq("task.execution.succeeded"), eq(1),
                eq(TOPIC), eq(0), eq(17L), eq("task-17"), anyString(), any(),
                eq(identity), eq(1L)))
                .thenReturn(new TaskExecutionService.ResultDecision("ACCEPTED", null));

        consumer.consume(record(TOPIC, "task-17", successEvent()), acknowledgment);

        verify(inboxService).processClaimed(eq(EVENT_ID), eq("task.execution.succeeded"), eq(1),
                eq(TOPIC), eq(0), eq(17L), eq("task-17"), anyString(), any(),
                eq(identity), eq(1L));
        verify(acknowledgment).acknowledge();
        verify(retryService, never()).markRetry(any(), anyLong(), anyString(), anyString(), any(), anyInt());
        verifyNoInteractions(deadLetterService);
    }

    /**


     * <pre>


     * 验证 Kafka Key 不匹配时持久化失败且不确认 Offset


     * 用途：确认消息 Key 与 Payload Task ID 不一致时进入错误处理，不提前确认源记录。


     * </pre>


     */


    @Test
    void shouldPersistInvalidKeyFailureAndNeverAcknowledgeTheOffset() {
        var physical = new KafkaRecordIdentityResolver.KafkaPhysicalIdentity("cluster-test", "topic-test-id");
        var identity = new TaskExecutionConsumerRetryService.RecordIdentity(
                "task-control.task-execution-results", "cluster-test", "topic-test-id",
                TOPIC, 0, 17L, EVENT_ID);
        when(identityResolver.resolve(TOPIC)).thenReturn(physical);
        when(retryService.claim(eq(identity), eq("test-consumer"), any(), eq(5)))
                .thenReturn(new TaskExecutionConsumerRetryService.ClaimDecision("CLAIMED", 1L, 1));

        assertThatThrownBy(() -> consumer.consume(record(TOPIC, "wrong-key", successEvent()), acknowledgment))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("INVALID_TASK_RESULT_RECORD");

        verify(retryService).markRetry(eq(identity), eq(1L), eq("INVALID_EVENT"),
                eq("KAFKA_KEY_TASK_ID_MISMATCH"), any(), eq(5));
        verifyNoInteractions(inboxService, deadLetterService);
        verify(acknowledgment, never()).acknowledge();
    }

    /**


     * <pre>


     * 验证格式错误记录必须先完成 DLT 确认


     * 用途：确认重试耗尽的无效消息只有完成死信 Broker 确认后才确认源 Offset。


     * </pre>


     */


    @Test
    void shouldForwardExhaustedMalformedRecordBeforeAcknowledgingSourceOffset() {
        var physical = new KafkaRecordIdentityResolver.KafkaPhysicalIdentity("cluster-test", "topic-test-id");
        var identity = new TaskExecutionConsumerRetryService.RecordIdentity(
                "task-control.task-execution-results", "cluster-test", "topic-test-id",
                TOPIC, 0, 18L, null);
        ConsumerRecord<String, byte[]> malformed = new ConsumerRecord<>(
                TOPIC, 0, 18L, "task-18", "{".getBytes(StandardCharsets.UTF_8));
        when(identityResolver.resolve(TOPIC)).thenReturn(physical);
        when(retryService.claim(eq(identity), eq("test-consumer"), any(), eq(5)))
                .thenReturn(new TaskExecutionConsumerRetryService.ClaimDecision("DLT_PENDING", 5L, 5));
        when(deadLetterService.forward(eq(malformed), eq(identity),
                eq("INVALID_EVENT"), eq("MALFORMED_EVENT_JSON"))).thenReturn(true);

        consumer.consume(malformed, acknowledgment);

        verify(deadLetterService).forward(malformed, identity, "INVALID_EVENT", "MALFORMED_EVENT_JSON");
        verify(acknowledgment).acknowledge();
        verifyNoInteractions(inboxService);
    }

    /**
     * <pre>
     * 构造 Kafka 测试记录
     * 用途：使用指定 Topic、Key 和 JSON 内容构造 ConsumerRecord，验证消息适配行为。
     * </pre>
     */
    private static ConsumerRecord<String, byte[]> record(String topic, String key, String value) {
        return new ConsumerRecord<>(topic, 0, 17L, key, value.getBytes(StandardCharsets.UTF_8));
    }

    /**
     * <pre>
     * 构造成功事件 JSON
     * 用途：返回符合当前 V1 Envelope 和成功 Payload 契约的测试消息。
     * </pre>
     */
    private static String successEvent() {
        return """
                {
                  "eventId": "%s",
                  "eventType": "task.execution.succeeded",
                  "schemaVersion": 1,
                  "occurredAt": "2026-12-09T00:00:00Z",
                  "createdAt": "2026-12-09T00:00:01Z",
                  "producer": "worker-runtime",
                  "subject": "task/task-17",
                  "correlationId": "corr-17",
                  "payload": {
                    "taskId": "task-17",
                    "attemptId": "attempt-17",
                    "fencingToken": 1,
                    "outputManifestRef": "manifest://task-17/attempt-17",
                    "resultDigest": "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
                  }
                }
                """.formatted(EVENT_ID);
    }
}
