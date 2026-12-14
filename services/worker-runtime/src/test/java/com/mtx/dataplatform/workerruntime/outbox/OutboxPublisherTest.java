package com.mtx.dataplatform.workerruntime.outbox;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.clients.producer.RecordMetadata;
import org.apache.kafka.common.header.Header;
import org.junit.jupiter.api.Test;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * <pre>
 * Outbox Publisher Header 测试
 * 用途：验证发布记录的 Key、完整 JSON 和五个标准 Header 来自已持久化 Outbox，且 SENT 位点仍被记录。
 * </pre>
 */
class OutboxPublisherTest {
    private static final String EVENT_ID = "4d2a0c5e-2f9a-4c8f-8b7d-9f5b4d2c1a00";
    private static final String EVENT_TYPE = "task.execution.succeeded";
    private static final String TASK_ID = "task-1";
    private static final String CORRELATION_ID = "correlation-1";
    private static final String PAYLOAD = "{"
            + "\"eventId\":\"" + EVENT_ID + "\","
            + "\"eventType\":\"" + EVENT_TYPE + "\","
            + "\"schemaVersion\":1,"
            + "\"correlationId\":\"" + CORRELATION_ID + "\","
            + "\"payload\":{\"taskId\":\"" + TASK_ID + "\"}"
            + "}";

    @Test
    void publishesTaskIdKeyCompleteJsonAndStandardHeaders() throws Exception {
        OutboxStore store = mock(OutboxStore.class);
        KafkaTemplate<String, byte[]> kafka = mock(KafkaTemplate.class);
        OutboxStore.Claim claim = new OutboxStore.Claim(
                7L, EVENT_ID, EVENT_TYPE, TASK_ID, PAYLOAD, "token-1");
        when(store.claimNext(any())).thenReturn(claim, (OutboxStore.Claim) null);
        RecordMetadata metadata = mock(RecordMetadata.class);
        when(metadata.partition()).thenReturn(2);
        when(metadata.offset()).thenReturn(11L);
        SendResult<String, byte[]> sendResult = mock(SendResult.class);
        when(sendResult.getRecordMetadata()).thenReturn(metadata);
        when(kafka.send(any(ProducerRecord.class)))
                .thenReturn(CompletableFuture.completedFuture(sendResult));
        OutboxPublisher publisher = publisher(store, kafka);

        publisher.publishPending();

        org.mockito.ArgumentCaptor<ProducerRecord<String, byte[]>> captor =
                org.mockito.ArgumentCaptor.forClass(ProducerRecord.class);
        verify(kafka).send(captor.capture());
        ProducerRecord<String, byte[]> record = captor.getValue();
        assertEquals(TASK_ID, record.key());
        String value = new String(record.value(), StandardCharsets.UTF_8);
        assertEquals(PAYLOAD, value);
        JsonNode json = new ObjectMapper().readTree(value);
        assertEquals(EVENT_ID, json.path("eventId").asText());
        assertEquals(EVENT_TYPE, json.path("eventType").asText());
        assertEquals(1, json.path("schemaVersion").intValue());
        assertEquals(CORRELATION_ID, json.path("correlationId").asText());
        assertEquals(TASK_ID, json.path("payload").path("taskId").asText());
        assertEquals(EVENT_ID, header(record, "eventId"));
        assertEquals(EVENT_TYPE, header(record, "eventType"));
        assertEquals("1", header(record, "schemaVersion"));
        assertEquals(CORRELATION_ID, header(record, "correlationId"));
        assertEquals("application/json", header(record, "content-type"));
        verify(store).markSent(claim, 2, 11L);
    }

    @Test
    void doesNotPublishWhenCorrelationIdIsMissing() throws Exception {
        OutboxStore store = mock(OutboxStore.class);
        KafkaTemplate<String, byte[]> kafka = mock(KafkaTemplate.class);
        String payload = "{"
                + "\"eventId\":\"" + EVENT_ID + "\","
                + "\"eventType\":\"" + EVENT_TYPE + "\","
                + "\"schemaVersion\":1,"
                + "\"payload\":{\"taskId\":\"" + TASK_ID + "\"}"
                + "}";
        OutboxStore.Claim claim = new OutboxStore.Claim(
                8L, EVENT_ID, EVENT_TYPE, TASK_ID, payload, "token-2");
        when(store.claimNext(any())).thenReturn(claim, (OutboxStore.Claim) null);
        OutboxPublisher publisher = publisher(store, kafka);

        publisher.publishPending();

        verify(kafka, never()).send(any(ProducerRecord.class));
        verify(store).markRetry(claim, "ILLEGALARGUMENTEXCEPTION");
        verify(store, never()).markSent(any(), anyInt(), anyLong());
    }

    private static OutboxPublisher publisher(OutboxStore store, KafkaTemplate<String, byte[]> kafka) {
        return new OutboxPublisher(store, kafka, new ObjectMapper(), true,
                Duration.ofSeconds(30), Duration.ofSeconds(5), 20);
    }

    private static String header(ProducerRecord<String, byte[]> record, String name) {
        Header found = null;
        int count = 0;
        for (Header candidate : record.headers().headers(name)) {
            count++;
            found = candidate;
        }
        assertEquals(1, count);
        assertNotNull(found);
        return new String(found.value(), StandardCharsets.UTF_8);
    }
}
