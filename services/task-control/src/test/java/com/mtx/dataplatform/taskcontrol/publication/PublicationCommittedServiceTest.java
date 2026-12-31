package com.mtx.dataplatform.taskcontrol.publication;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.taskcontrol.execution.TaskExecutionConsumerRetryService;
import com.mtx.dataplatform.taskcontrol.execution.TaskExecutionService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.startsWith;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class PublicationCommittedServiceTest {

    private static final String EVENT_ID = "9f3d3e1a-8a53-4e6b-9a8e-cc1f2a8e4a01";
    private static final String PIPELINE_ID = "203cdb3f-0a84-430a-9973-c227736524e2";
    private static final String PUBLICATION_ID = "mt-dwd-publication-001";
    private static final String ODS_ROW_REF =
            "ods-row://ods_meituan_order/ods-task-1/ods-attempt-1/1/1";
    private static final String MESSAGE = """
            {"eventId":"9f3d3e1a-8a53-4e6b-9a8e-cc1f2a8e4a01",
             "eventType":"dataset.publication.committed","schemaVersion":1,
             "correlationId":"mt-dwd-publication-001","payload":{
             "publicationId":"mt-dwd-publication-001",
             "datasetId":"dataset.example.meituan-order",
             "datasetVersionId":"version-1",
             "odsRowRef":"ods-row://ods_meituan_order/ods-task-1/ods-attempt-1/1/1"}}
            """;

    @Mock private JdbcTemplate jdbc;
    @Mock private TransactionTemplate transaction;
    @Mock private TaskExecutionService taskExecution;
    @Mock private TaskExecutionConsumerRetryService retryService;
    private PublicationCommittedService service;

    @BeforeEach
    void setUp() {
        service = new PublicationCommittedService(
                new ObjectMapper(), jdbc, transaction, taskExecution, retryService, PIPELINE_ID, "v1");
        org.mockito.Mockito.lenient().when(transaction.execute(any(TransactionCallback.class)))
                .thenAnswer(invocation -> {
                    TransactionCallback<?> callback = invocation.getArgument(0);
                    return callback.doInTransaction(new SimpleTransactionStatus());
                });
    }

    @Test
    void createsDwdTaskOnceForCommittedMeituanOdsPublication() {
        when(jdbc.update(startsWith("INSERT INTO task_publication_committed_inbox"), any(Object[].class)))
                .thenReturn(1);
        when(jdbc.update(startsWith("UPDATE task_publication_committed_inbox"), any(Object[].class)))
                .thenReturn(1);
        when(taskExecution.createTask(any())).thenReturn(
                new TaskExecutionService.TaskAssignment("task-dwd-1", "attempt-1", 1L, "RUNNING", "req-1"));

        var result = service.process(MESSAGE.getBytes(StandardCharsets.UTF_8));

        assertThat(result.disposition()).isEqualTo("TASK_CREATED");
        assertThat(result.taskId()).isEqualTo("task-dwd-1");
        verify(taskExecution).createTask(org.mockito.ArgumentMatchers.argThat(command ->
                PublicationCommittedService.DWD_TASK_TYPE.equals(command.taskType())
                        && PIPELINE_ID.equals(command.pipelineId())
                        && "v1".equals(command.pipelineVersion())
                        && ODS_ROW_REF.equals(command.inputRefs().getFirst().ref())
                        && command.inputRefs().getFirst().version().matches("[a-f0-9]{64}")));
    }

    @Test
    void returnsDuplicateWhenSameEventIsRedelivered() {
        when(jdbc.queryForList(contains("WHERE event_id = ?"), eq(String.class), eq(EVENT_ID)))
                .thenReturn(List.of(messageDigest()));

        var result = service.process(MESSAGE.getBytes(StandardCharsets.UTF_8));

        assertThat(result.disposition()).isEqualTo("DUPLICATE");
        verifyNoInteractions(transaction, taskExecution);
    }

    @Test
    void treatsSamePublicationAsDuplicateWhenExistingInboxIsTaskCreatedWithTaskId() {
        stubPublicationIdConflict("TASK_CREATED", "existing-dwd-task");

        var result = service.process(MESSAGE.getBytes(StandardCharsets.UTF_8));

        assertThat(result.disposition()).isEqualTo("DUPLICATE");
        assertThat(result.taskId()).isEqualTo("existing-dwd-task");
        verify(taskExecution, never()).createTask(any());
        verify(retryService, never()).markProcessedInTransaction(any(), anyLong());
    }

    @Test
    void failsClosedWhenExistingInboxIsProcessingWithEmptyTaskId() {
        stubPublicationIdConflict("PROCESSING", null);

        assertThatThrownBy(() -> service.process(MESSAGE.getBytes(StandardCharsets.UTF_8)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("PUBLICATION_INBOX_NOT_TERMINAL");
        verify(taskExecution, never()).createTask(any());
        verify(retryService, never()).markProcessedInTransaction(any(), anyLong());
    }

    @Test
    void failsClosedWhenExistingInboxIsTaskCreatedWithoutTaskId() {
        stubPublicationIdConflict("TASK_CREATED", " ");

        assertThatThrownBy(() -> service.process(MESSAGE.getBytes(StandardCharsets.UTF_8)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("PUBLICATION_INBOX_NOT_TERMINAL");
        verify(retryService, never()).markProcessedInTransaction(any(), anyLong());
    }

    @Test
    void doesNotAckWhenClaimedDeliveryHitsNonTerminalPublicationInbox() {
        stubPublicationIdConflict("PROCESSING", null);
        TaskExecutionConsumerRetryService.RecordIdentity identity =
                new TaskExecutionConsumerRetryService.RecordIdentity(
                        "group", "cluster", "topic-id", "topic", 0, 1L, EVENT_ID);

        assertThatThrownBy(() -> service.processClaimed(
                MESSAGE.getBytes(StandardCharsets.UTF_8), identity, 1L))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("PUBLICATION_INBOX_NOT_TERMINAL");
        verify(retryService, never()).markProcessedInTransaction(any(), anyLong());
    }

    @Test
    void treatsSameEventAndSameBytesAsDuplicateWhenConcurrentInsertWins() {
        when(jdbc.update(startsWith("INSERT INTO task_publication_committed_inbox"), any(Object[].class)))
                .thenThrow(new DuplicateKeyException("duplicate"));
        when(jdbc.queryForObject(contains("WHERE event_id = ? FOR UPDATE"), eq(String.class), eq(EVENT_ID)))
                .thenReturn(messageDigest());

        var result = service.process(MESSAGE.getBytes(StandardCharsets.UTF_8));

        assertThat(result.disposition()).isEqualTo("DUPLICATE");
        verify(taskExecution, never()).createTask(any());
    }

    @Test
    void rejectsSameEventIdWithDifferentMessageBytesOnLookup() {
        when(jdbc.queryForList(contains("WHERE event_id = ?"), eq(String.class), eq(EVENT_ID)))
                .thenReturn(List.of("b".repeat(64)));

        assertThatThrownBy(() -> service.process(MESSAGE.getBytes(StandardCharsets.UTF_8)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("EVENT_ID_PAYLOAD_CONFLICT");
        verifyNoInteractions(taskExecution);
    }

    @Test
    void rejectsSameEventIdWithDifferentMessageBytesOnInsertConflict() {
        when(jdbc.update(startsWith("INSERT INTO task_publication_committed_inbox"), any(Object[].class)))
                .thenThrow(new DuplicateKeyException("duplicate"));
        when(jdbc.queryForObject(contains("WHERE event_id = ? FOR UPDATE"), eq(String.class), eq(EVENT_ID)))
                .thenReturn("b".repeat(64));

        assertThatThrownBy(() -> service.process(MESSAGE.getBytes(StandardCharsets.UTF_8)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("EVENT_ID_PAYLOAD_CONFLICT");
        verify(taskExecution, never()).createTask(any());
        verify(retryService, never()).markProcessedInTransaction(any(), anyLong());
    }

    @Test
    void rejectsOtherDatasets() {
        String other = MESSAGE.replace("dataset.example.meituan-order", "dataset.example.taobao-shangou-order");
        assertThatThrownBy(() -> service.process(other.getBytes(StandardCharsets.UTF_8)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("PUBLICATION_DATASET_NOT_MEITUAN_ORDER_ODS");
        verifyNoInteractions(taskExecution);
    }

    private void stubPublicationIdConflict(String disposition, String taskId) {
        when(jdbc.update(startsWith("INSERT INTO task_publication_committed_inbox"), any(Object[].class)))
                .thenThrow(new DuplicateKeyException("duplicate"));
        when(jdbc.queryForObject(contains("WHERE event_id = ? FOR UPDATE"), eq(String.class), eq(EVENT_ID)))
                .thenThrow(new org.springframework.dao.EmptyResultDataAccessException(1));
        when(jdbc.query(contains("WHERE publication_id = ?"), any(RowMapper.class), eq(PUBLICATION_ID)))
                .thenAnswer(invocation -> {
                    RowMapper<?> mapper = invocation.getArgument(1);
                    ResultSet rs = mock(ResultSet.class);
                    when(rs.getString("disposition")).thenReturn(disposition);
                    when(rs.getString("task_id")).thenReturn(taskId);
                    return List.of(mapper.mapRow(rs, 0));
                });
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
