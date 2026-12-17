package com.mtx.dataplatform.taskcontrol.ingestion;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.taskcontrol.execution.TaskExecutionService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class IngestionRecordAcceptedServiceTest {
    private static final String EVENT_ID = "9f3d3e1a-8a53-4e6b-9a8e-cc1f2a8e4a01";
    private static final String RECORD_ID = "7f3d3e1a-8a53-4e6b-9a8e-cc1f2a8e4a01";
    private static final String PIPELINE_ID = "6f3d3e1a-8a53-4e6b-9a8e-cc1f2a8e4a01";
    private static final String PAYLOAD_DIGEST = "a".repeat(64);
    private static final String MESSAGE = """
            {"eventId":"9f3d3e1a-8a53-4e6b-9a8e-cc1f2a8e4a01","eventType":"ingestion.record.accepted",
             "schemaVersion":1,"correlationId":"corr-123","payload":{
             "ingestionRecordId":"7f3d3e1a-8a53-4e6b-9a8e-cc1f2a8e4a01",
             "sourceId":"pos","sourceInstanceId":"store-01","sourceEventId":"order-100",
             "payloadSha256":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
             "rawPayloadRef":"ingestion-record/7f3d3e1a-8a53-4e6b-9a8e-cc1f2a8e4a01/raw-payload"}}
            """;

    @Mock private JdbcTemplate jdbc;
    @Mock private TransactionTemplate transaction;
    @Mock private TaskExecutionService taskExecution;
    @Mock private PipelineVersionClient pipeline;
    private IngestionSourceRoutes routes;
    private IngestionRecordAcceptedService service;

    @BeforeEach
    void setUp() {
        routes = new IngestionSourceRoutes();
        routes.setRoutes(Map.of("pos", new IngestionSourceRoutes.Route(PIPELINE_ID, "v1", "ORDER_INGEST")));
        service = new IngestionRecordAcceptedService(new ObjectMapper(), jdbc, transaction,
                taskExecution, pipeline, routes);
        lenient().when(transaction.execute(any(TransactionCallback.class))).thenAnswer(invocation -> {
            TransactionCallback<?> callback = invocation.getArgument(0);
            return callback.doInTransaction(new SimpleTransactionStatus());
        });
    }

    @Test
    void createsTaskAfterExactPublishedPipelineValidation() {
        when(jdbc.update(startsWith("INSERT INTO task_ingestion_event_inbox"), any(Object[].class))).thenReturn(1);
        when(jdbc.update(startsWith("UPDATE task_ingestion_event_inbox"), any(Object[].class))).thenReturn(1);
        when(taskExecution.createTask(any())).thenReturn(
                new TaskExecutionService.TaskAssignment("task-1", "attempt-1", 1L, "RUNNING", "request-1"));

        var result = service.process(MESSAGE.getBytes(StandardCharsets.UTF_8));

        assertThat(result.disposition()).isEqualTo("TASK_CREATED");
        assertThat(result.taskId()).isEqualTo("task-1");
        verify(pipeline).requirePublished(PIPELINE_ID, "v1");
        verify(taskExecution).createTask(argThat(command ->
                command.taskType().equals("ORDER_INGEST")
                        && command.pipelineId().equals(PIPELINE_ID)
                        && command.pipelineVersion().equals("v1")
                        && command.inputRefs().get(0).ref().equals(
                        "ingestion-record/" + RECORD_ID + "/raw-payload")
                        && command.inputRefs().get(0).version().equals(PAYLOAD_DIGEST)
                        && command.correlationId().equals("corr-123")));
    }

    @Test
    void returnsDuplicateBeforePipelineLookupWhenPreviouslyAcceptedEventIsRedelivered() {
        when(jdbc.queryForList(contains("WHERE event_id = ?"), eq(String.class), eq(EVENT_ID)))
                .thenReturn(List.of(messageDigest()));

        var result = service.process(MESSAGE.getBytes(StandardCharsets.UTF_8));

        assertThat(result.disposition()).isEqualTo("DUPLICATE");
        verifyNoInteractions(pipeline, transaction, taskExecution);
        verify(jdbc, times(1)).queryForList(anyString(), eq(String.class), eq(EVENT_ID));
    }

    @Test
    void rejectsConflictingBytesBeforePipelineLookupForPreviouslyAcceptedEvent() {
        when(jdbc.queryForList(contains("WHERE event_id = ?"), eq(String.class), eq(EVENT_ID)))
                .thenReturn(List.of("b".repeat(64)));

        assertThatThrownBy(() -> service.process(MESSAGE.getBytes(StandardCharsets.UTF_8)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("EVENT_ID_PAYLOAD_CONFLICT");
        verifyNoInteractions(pipeline, transaction, taskExecution);
    }

    @Test
    void rejectsRawPayloadReferenceThatDoesNotMatchIngestionRecordId() {
        String otherId = "8f3d3e1a-8a53-4e6b-9a8e-cc1f2a8e4a01";
        String malformed = MESSAGE.replace("ingestion-record/" + RECORD_ID + "/raw-payload",
                "ingestion-record/" + otherId + "/raw-payload");

        assertThatThrownBy(() -> service.process(malformed.getBytes(StandardCharsets.UTF_8)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("INGESTION_EVENT_PAYLOAD_INVALID");
        verifyNoInteractions(jdbc, pipeline, transaction, taskExecution);
    }

    @Test
    void treatsSameEventAndSameBytesAsDuplicateWhenConcurrentInsertWins() {
        when(jdbc.update(startsWith("INSERT INTO task_ingestion_event_inbox"), any(Object[].class)))
                .thenThrow(new DuplicateKeyException("duplicate"));
        when(jdbc.queryForObject(contains("WHERE event_id = ?"), eq(String.class), eq(EVENT_ID)))
                .thenReturn(messageDigest());

        var result = service.process(MESSAGE.getBytes(StandardCharsets.UTF_8));

        assertThat(result.disposition()).isEqualTo("DUPLICATE");
        verifyNoInteractions(taskExecution);
    }

    @Test
    void rejectsSameEventIdWithDifferentMessageBytes() {
        when(jdbc.update(startsWith("INSERT INTO task_ingestion_event_inbox"), any(Object[].class)))
                .thenThrow(new DuplicateKeyException("duplicate"));
        when(jdbc.queryForObject(contains("WHERE event_id = ?"), eq(String.class), eq(EVENT_ID)))
                .thenReturn("b".repeat(64));

        assertThatThrownBy(() -> service.process(MESSAGE.getBytes(StandardCharsets.UTF_8)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("EVENT_ID_PAYLOAD_CONFLICT");
        verifyNoInteractions(taskExecution);
    }

    @Test
    void rejectsRecordIdentityClaimedByAnotherEventId() {
        when(jdbc.update(startsWith("INSERT INTO task_ingestion_event_inbox"), any(Object[].class)))
                .thenThrow(new DuplicateKeyException("duplicate"));
        when(jdbc.queryForObject(contains("WHERE event_id = ?"), eq(String.class), eq(EVENT_ID)))
                .thenThrow(new org.springframework.dao.EmptyResultDataAccessException(1));
        when(jdbc.queryForObject(contains("WHERE ingestion_record_id = ?"), eq(Integer.class), eq(RECORD_ID)))
                .thenReturn(1);

        assertThatThrownBy(() -> service.process(MESSAGE.getBytes(StandardCharsets.UTF_8)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("INGESTION_RECORD_ALREADY_CLAIMED_BY_DIFFERENT_EVENT");
        verifyNoInteractions(taskExecution);
    }

    @Test
    void doesNotOpenLocalTransactionWhenPipelineVersionIsNotPublished() {
        doThrow(new IllegalStateException("PIPELINE_VERSION_NOT_PUBLISHED"))
                .when(pipeline).requirePublished(PIPELINE_ID, "v1");

        assertThatThrownBy(() -> service.process(MESSAGE.getBytes(StandardCharsets.UTF_8)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("PIPELINE_VERSION_NOT_PUBLISHED");
        verifyNoInteractions(transaction);
        verify(jdbc).queryForList(anyString(), eq(String.class), eq(EVENT_ID));
        verifyNoInteractions(taskExecution);
    }

    @Test
    void propagatesTaskCreationFailureSoInboxAndTaskWorkRollBackTogether() {
        when(jdbc.update(startsWith("INSERT INTO task_ingestion_event_inbox"), any(Object[].class))).thenReturn(1);
        doThrow(new IllegalStateException("task creation failed"))
                .when(taskExecution).createTask(any());

        assertThatThrownBy(() -> service.process(MESSAGE.getBytes(StandardCharsets.UTF_8)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("task creation failed");
        verify(jdbc, never()).update(startsWith("UPDATE task_ingestion_event_inbox"), any(Object[].class));
    }

    private static String messageDigest() {
        try {
            return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                    .digest(MESSAGE.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception exception) {
            throw new IllegalStateException(exception);
        }
    }
}
