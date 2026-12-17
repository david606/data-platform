package com.mtx.dataplatform.taskcontrol.execution;

import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.clients.producer.RecordMetadata;
import org.apache.kafka.common.TopicPartition;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.sql.ResultSet;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * DLT 转发服务单元测试。
 * 验证租约、目标 Topic、原始记录保留、Broker 确认和 Ledger 状态边界。
 */
@ExtendWith(MockitoExtension.class)
class TaskExecutionDeadLetterServiceTest {

    @Mock private JdbcTemplate jdbcTemplate;
    @Mock private TransactionTemplate transactionTemplate;
    @Mock private KafkaTemplate<String, byte[]> kafkaTemplate;
    @Mock private ResultSet resultSet;
    @Mock private SendResult<String, byte[]> sendResult;
    @Mock private RecordMetadata metadata;

    private TaskExecutionDeadLetterService service;

    @BeforeEach
    @SuppressWarnings({"unchecked", "rawtypes"})
    void setUp() throws Exception {
        service = new TaskExecutionDeadLetterService(
                jdbcTemplate, transactionTemplate, kafkaTemplate,
                "dp.task.execution-dead-letter.v1", "test-instance");

        lenient().when(transactionTemplate.execute(any(TransactionCallback.class))).thenAnswer(invocation -> {
            TransactionCallback callback = invocation.getArgument(0);
            return callback.doInTransaction(mock(TransactionStatus.class));
        });
        lenient().when(jdbcTemplate.update(anyString(), any(Object[].class))).thenReturn(1);
        lenient().when(resultSet.getString("forwarding_status")).thenReturn("PENDING");
        lenient().when(resultSet.getInt("forwarding_attempt_count")).thenReturn(0);
        lenient().when(resultSet.getLong("claim_token")).thenReturn(0L);
        lenient().when(resultSet.getBoolean("lease_active")).thenReturn(false);
        doAnswer(invocation -> {
            RowMapper mapper = invocation.getArgument(1);
            return mapper.mapRow(resultSet, 0);
        }).when(jdbcTemplate).queryForObject(anyString(), any(RowMapper.class), any(Object[].class));

        lenient().when(sendResult.getRecordMetadata()).thenReturn(metadata);
        lenient().when(metadata.topic()).thenReturn("dp.ingestion.record-accepted-dead-letter.v1");
        lenient().when(metadata.partition()).thenReturn(2);
        lenient().when(metadata.offset()).thenReturn(91L);
        lenient().doAnswer(invocation -> {
            Consumer<TransactionStatus> callback = invocation.getArgument(0);
            callback.accept(mock(TransactionStatus.class));
            return null;
        }).when(transactionTemplate).executeWithoutResult(any());
    }

    @Test
    void sendsOriginalRecordToExplicitTopicAndPersistsBrokerConfirmation() {
        var source = new ConsumerRecord<String, byte[]>(
                "dp.ingestion.record-accepted.v1", 1, 23L, "source-key",
                new byte[]{1, 2, 3});
        source.headers().add("x-source", new byte[]{9});
        var identity = identity();
        when(kafkaTemplate.send(any(ProducerRecord.class)))
                .thenReturn(CompletableFuture.completedFuture(sendResult));

        assertThat(service.forward(source, identity, "INGESTION_PROCESSING",
                "RETRY_EXHAUSTED", "dp.ingestion.record-accepted-dead-letter.v1")).isTrue();

        ArgumentCaptor<ProducerRecord<String, byte[]>> captor =
                ArgumentCaptor.forClass(ProducerRecord.class);
        verify(kafkaTemplate).send(captor.capture());
        ProducerRecord<String, byte[]> sent = captor.getValue();
        assertThat(sent.topic()).isEqualTo("dp.ingestion.record-accepted-dead-letter.v1");
        assertThat(sent.key()).isEqualTo("source-key");
        assertThat(sent.value()).containsExactly(1, 2, 3);
        assertThat(sent.headers().lastHeader("x-source").value()).containsExactly(9);
        assertThat(sent.headers().lastHeader("x-dp-dlt-error-code").value())
                .containsExactly("RETRY_EXHAUSTED".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        verify(jdbcTemplate).update(contains("SET forwarding_status = 'CONFIRMED'"),
                any(Object[].class));
    }

    @Test
    void confirmedLedgerEntryIsIdempotentAndDoesNotSendAgain() throws Exception {
        when(resultSet.getString("forwarding_status")).thenReturn("CONFIRMED");

        assertThat(service.forward(source(), identity(), "INGESTION_PROCESSING",
                "RETRY_EXHAUSTED", "dp.ingestion.record-accepted-dead-letter.v1")).isTrue();

        verifyNoInteractions(kafkaTemplate);
        verify(jdbcTemplate, never()).update(contains("SET forwarding_status = 'CONFIRMED'"),
                any(Object[].class));
    }

    @Test
    void activeForwardingLeasePreventsConcurrentSend() throws Exception {
        when(resultSet.getString("forwarding_status")).thenReturn("PROCESSING");
        when(resultSet.getBoolean("lease_active")).thenReturn(true);

        assertThat(service.forward(source(), identity(), "INGESTION_PROCESSING",
                "RETRY_EXHAUSTED", "dp.ingestion.record-accepted-dead-letter.v1")).isFalse();

        verifyNoInteractions(kafkaTemplate);
    }

    @Test
    void brokerFailureReleasesLeaseAndNeverConfirmsLedger() {
        CompletableFuture<SendResult<String, byte[]>> failed = new CompletableFuture<>();
        failed.completeExceptionally(new IllegalStateException("broker unavailable"));
        when(kafkaTemplate.send(any(ProducerRecord.class))).thenReturn(failed);

        assertThatThrownBy(() -> service.forward(source(), identity(), "INGESTION_PROCESSING",
                "RETRY_EXHAUSTED", "dp.ingestion.record-accepted-dead-letter.v1"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("DLT_BROKER_CONFIRMATION_FAILED");

        verify(jdbcTemplate).update(contains("SET forwarding_status = 'PENDING'"),
                any(Object[].class));
        verify(jdbcTemplate, never()).update(contains("SET forwarding_status = 'CONFIRMED'"),
                any(Object[].class));
    }

    private static ConsumerRecord<String, byte[]> source() {
        return new ConsumerRecord<>("dp.ingestion.record-accepted.v1", 1, 23L,
                "source-key", new byte[]{1, 2, 3});
    }

    private static TaskExecutionConsumerRetryService.RecordIdentity identity() {
        return new TaskExecutionConsumerRetryService.RecordIdentity(
                "task-control.ingestion-record-accepted", "cluster-id", "topic-id",
                "dp.ingestion.record-accepted.v1", 1, 23L, "event-id");
    }
}
