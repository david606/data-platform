package com.mtx.dataplatform.taskcontrol.publication;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.taskcontrol.execution.KafkaRecordIdentityResolver;
import com.mtx.dataplatform.taskcontrol.execution.TaskExecutionConsumerRetryService;
import com.mtx.dataplatform.taskcontrol.execution.TaskExecutionDeadLetterService;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.kafka.support.Acknowledgment;

import java.nio.charset.StandardCharsets;
import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 同一个 Topic 内按 {@code schemaVersion} 路由到正确下游服务的约束。
 *
 * <p>这是「扩展事件契约不破坏已验收链路」在消费侧的可执行证明：
 * v1 必须仍然走 ODS→DWD 服务，v2 必须走 DWS→ADS 服务，v3 必须走 DWD→DIM 服务，
 * 三者互不串台；未知版本不得按任一形态猜测解析。</p>
 */
@ExtendWith(MockitoExtension.class)
class PublicationCommittedKafkaConsumerRoutingTest {

    private static final String TOPIC = "dp.dataset.publication-committed.v1";

    @Mock private KafkaRecordIdentityResolver identityResolver;
    @Mock private TaskExecutionConsumerRetryService retryService;
    @Mock private PublicationCommittedService dwdService;
    @Mock private PublicationCommittedDwdDimService dwdDimService;
    @Mock private PublicationCommittedDwsAdsService dwsAdsService;
    @Mock private TaskExecutionDeadLetterService deadLetterService;
    @Mock private Acknowledgment acknowledgment;

    private PublicationCommittedKafkaConsumer consumer;

    @BeforeEach
    void setUp() {
        consumer = new PublicationCommittedKafkaConsumer(
                new ObjectMapper(), identityResolver, retryService, dwdService, dwdDimService, dwsAdsService,
                deadLetterService, TOPIC + "-dlt", "test-owner", 5, Duration.ofMinutes(2));
        when(identityResolver.resolve(anyString())).thenReturn(
                new KafkaRecordIdentityResolver.KafkaPhysicalIdentity("cluster", "topic-id"));
        when(retryService.claim(any(), anyString(), any(), anyInt())).thenReturn(
                new TaskExecutionConsumerRetryService.ClaimDecision("CLAIMED", 3L, 1));
    }

    @Test
    void routesVersionOneToOdsToDwdService() {
        byte[] payload = message(1, "dataset.example.meituan-order", """
                "odsRowRef":"ods-row://ods_meituan_order/t/a/1/1\"""");

        consumer.consume(record(payload), acknowledgment);

        verify(dwdService).processClaimed(eq(payload), any(), eq(3L));
        verify(dwdDimService, never()).processClaimed(any(), any(), anyLong());
        verify(dwsAdsService, never()).processClaimed(any(), any(), anyLong());
        verify(acknowledgment).acknowledge();
    }

    @Test
    void routesVersionTwoToDwsToAdsService() {
        byte[] payload = message(2, "dataset.example.dws-meituan-order-status-daily", """
                "inputManifestRef":"dws-window://2026-12-31",
                 "inputManifestDigest":"73b9159d3e174731704d69e59a6f844e6bb9fa617725d954cf0580d981eb790c\"""");

        consumer.consume(record(payload), acknowledgment);

        verify(dwsAdsService).processClaimed(eq(payload), any(), eq(3L));
        verify(dwdService, never()).processClaimed(any(), any(), anyLong());
        verify(dwdDimService, never()).processClaimed(any(), any(), anyLong());
        verify(acknowledgment).acknowledge();
    }

    @Test
    void routesVersionThreeToDwdToDimService() {
        byte[] payload = message(3, "dataset.example.dwd-meituan-order", """
                "odsRowRef":"ods-row://ods_meituan_order/t/a/1/1",
                 "inputManifestDigest":"377dcee0381a4f25af63323a3214a4adf553e65e289211642e53d4bd393e8c3b\"""");

        consumer.consume(record(payload), acknowledgment);

        verify(dwdDimService).processClaimed(eq(payload), any(), eq(3L));
        verify(dwdService, never()).processClaimed(any(), any(), anyLong());
        verify(dwsAdsService, never()).processClaimed(any(), any(), anyLong());
        verify(acknowledgment).acknowledge();
    }

    @Test
    void unknownSchemaVersionIsNotGuessedAndDoesNotAck() {
        byte[] payload = message(4, "dataset.example.dws-meituan-order-status-daily", """
                "inputManifestRef":"dws-window://2026-12-31",
                 "inputManifestDigest":"73b9159d3e174731704d69e59a6f844e6bb9fa617725d954cf0580d981eb790c\"""");

        assertThatThrownBy(() -> consumer.consume(record(payload), acknowledgment))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("PUBLICATION_SCHEMA_VERSION_UNSUPPORTED");

        verify(dwdService, never()).processClaimed(any(), any(), anyLong());
        verify(dwdDimService, never()).processClaimed(any(), any(), anyLong());
        verify(dwsAdsService, never()).processClaimed(any(), any(), anyLong());
        verify(acknowledgment, never()).acknowledge();
        verify(retryService).markRetry(any(), eq(3L), eq("PUBLICATION_PROCESSING"), anyString(), any(), anyInt());
    }

    @Test
    void missingSchemaVersionIsRejectedBeforeAnyBusinessParsing() {
        byte[] payload = """
                {"eventId":"1a2b3c4d-1111-4e6b-9a8e-cc1f2a8e4a01",
                 "eventType":"dataset.publication.committed",
                 "correlationId":"p1","payload":{"publicationId":"p1"}}
                """.getBytes(StandardCharsets.UTF_8);

        assertThatThrownBy(() -> consumer.consume(record(payload), acknowledgment))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("PUBLICATION_EVENT_SCHEMA_VERSION_MISSING");

        verify(dwdService, never()).processClaimed(any(), any(), anyLong());
        verify(dwdDimService, never()).processClaimed(any(), any(), anyLong());
        verify(dwsAdsService, never()).processClaimed(any(), any(), anyLong());
        verify(acknowledgment, never()).acknowledge();
    }

    @Test
    void alreadyProcessedRecordIsAcknowledgedWithoutBusinessWork() {
        when(retryService.claim(any(), anyString(), any(), anyInt())).thenReturn(
                new TaskExecutionConsumerRetryService.ClaimDecision("ALREADY_PROCESSED", 1L, 1));
        byte[] payload = message(2, "dataset.example.dws-meituan-order-status-daily", """
                "inputManifestRef":"dws-window://2026-12-31",
                 "inputManifestDigest":"73b9159d3e174731704d69e59a6f844e6bb9fa617725d954cf0580d981eb790c\"""");

        consumer.consume(record(payload), acknowledgment);

        verifyNoInteractions(dwdService, dwdDimService, dwsAdsService);
        verify(acknowledgment).acknowledge();
    }

    private static ConsumerRecord<String, byte[]> record(byte[] payload) {
        return new ConsumerRecord<>(TOPIC, 0, 11L, "publication-key", payload);
    }

    private static byte[] message(int schemaVersion, String datasetId, String extraFields) {
        String json = """
                {"eventId":"1a2b3c4d-1111-4e6b-9a8e-cc1f2a8e4a01",
                 "eventType":"dataset.publication.committed","schemaVersion":%d,
                 "correlationId":"p1","payload":{
                 "publicationId":"p1","datasetId":"%s","datasetVersionId":"v1",
                 %s}}
                """.formatted(schemaVersion, datasetId, extraFields);
        return json.getBytes(StandardCharsets.UTF_8);
    }
}
