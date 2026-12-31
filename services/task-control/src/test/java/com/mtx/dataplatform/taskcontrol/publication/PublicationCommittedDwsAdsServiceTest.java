package com.mtx.dataplatform.taskcontrol.publication;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.window.DwsWindowReference;
import com.mtx.dataplatform.taskcontrol.execution.TaskExecutionConsumerRetryService;
import com.mtx.dataplatform.taskcontrol.execution.TaskExecutionService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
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
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.startsWith;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * DWS COMMITTED → ADS 任务的单元约束。
 *
 * <p>覆盖：输入事实原样透传、幂等身份为 (taskType, publicationId)、重复投递不建第二个任务、
 * 非终态账本不得 ACK、输入非法与缺少 pipeline 配置必须失败关闭。</p>
 */
@ExtendWith(MockitoExtension.class)
class PublicationCommittedDwsAdsServiceTest {

    private static final String EVENT_ID = "1a2b3c4d-1111-4e6b-9a8e-cc1f2a8e4a01";
    private static final String PIPELINE_ID = "203cdb3f-0a84-430a-9973-c227736524e2";
    private static final String PUBLICATION_ID = "publication-dws-001";
    private static final String DATASET_ID = "dataset.example.dws-meituan-order-status-daily";
    private static final String STAT_DATE = "2026-12-31";
    private static final String WINDOW_REF = DwsWindowReference.format(STAT_DATE);
    private static final String WINDOW_VERSION = DwsWindowReference.version(STAT_DATE);

    private static final String MESSAGE = """
            {"eventId":"1a2b3c4d-1111-4e6b-9a8e-cc1f2a8e4a01",
             "eventType":"dataset.publication.committed","schemaVersion":2,
             "correlationId":"publication-dws-001","payload":{
             "publicationId":"publication-dws-001",
             "datasetId":"dataset.example.dws-meituan-order-status-daily",
             "datasetVersionId":"version-dws-001",
             "inputManifestRef":"dws-window://2026-12-31",
             "inputManifestDigest":"%s"}}
            """.formatted(WINDOW_VERSION);

    @Mock private JdbcTemplate jdbc;
    @Mock private TransactionTemplate transaction;
    @Mock private TaskExecutionService taskExecution;
    @Mock private TaskExecutionConsumerRetryService retryService;
    private PublicationCommittedDwsAdsService service;

    @BeforeEach
    void setUp() {
        service = new PublicationCommittedDwsAdsService(
                new ObjectMapper(), jdbc, transaction, taskExecution, retryService, PIPELINE_ID, "v1");
        org.mockito.Mockito.lenient().when(transaction.execute(any(TransactionCallback.class)))
                .thenAnswer(invocation -> {
                    TransactionCallback<?> callback = invocation.getArgument(0);
                    return callback.doInTransaction(new SimpleTransactionStatus());
                });
    }

    @Test
    void createsAdsTaskCarryingUpstreamPublicationInputFactsVerbatim() {
        stubLedgerInsertSucceeds();
        stubLedgerTerminalUpdate();
        when(taskExecution.createTask(any())).thenReturn(
                new TaskExecutionService.TaskAssignment("ads-task-1", "attempt-1", 1L, "RUNNING", "req-1"));

        var result = service.process(MESSAGE.getBytes(StandardCharsets.UTF_8));

        assertThat(result.disposition()).isEqualTo(PublicationCommittedDwsAdsService.LEDGER_TASK_CREATED);
        assertThat(result.taskId()).isEqualTo("ads-task-1");

        ArgumentCaptor<TaskExecutionService.TaskCreationCommand> captor =
                ArgumentCaptor.forClass(TaskExecutionService.TaskCreationCommand.class);
        verify(taskExecution).createTask(captor.capture());
        var command = captor.getValue();
        assertThat(command.taskType()).isEqualTo("MEITUAN_ORDER_ADS_DAILY_METRIC");
        assertThat(command.pipelineId()).isEqualTo(PIPELINE_ID);
        assertThat(command.pipelineVersion()).isEqualTo("v1");
        // inputRefs 必须等于上游 input_manifest_ref / digest，且 version 是窗口描述摘要。
        assertThat(command.inputRefs()).hasSize(1);
        assertThat(command.inputRefs().getFirst().ref()).isEqualTo(WINDOW_REF);
        assertThat(command.inputRefs().getFirst().version()).isEqualTo(WINDOW_VERSION);
        assertThat(command.resourceRefs()).isEmpty();
        // correlation_id 必须等于上游 publicationId。
        assertThat(command.correlationId()).isEqualTo(PUBLICATION_ID);
    }

    @Test
    void ledgerRecordsIdentityAndTerminalTaskId() {
        stubLedgerInsertSucceeds();
        stubLedgerTerminalUpdate();
        when(taskExecution.createTask(any())).thenReturn(
                new TaskExecutionService.TaskAssignment("ads-task-1", "attempt-1", 1L, "RUNNING", "req-1"));

        service.process(MESSAGE.getBytes(StandardCharsets.UTF_8));

        ArgumentCaptor<Object[]> insertArgs = ArgumentCaptor.forClass(Object[].class);
        verify(jdbc).update(startsWith("INSERT INTO task_publication_downstream_creation"), insertArgs.capture());
        Object[] values = insertArgs.getValue();
        assertThat(values[0]).isEqualTo("MEITUAN_ORDER_ADS_DAILY_METRIC");
        assertThat(values[1]).isEqualTo(PUBLICATION_ID);
        assertThat(values[2]).isEqualTo(DATASET_ID);
        assertThat(values[3]).isEqualTo("version-dws-001");
        assertThat(values[4]).isEqualTo(EVENT_ID);
        assertThat(values[6]).isEqualTo(WINDOW_REF);
        assertThat(values[7]).isEqualTo(WINDOW_VERSION);

        ArgumentCaptor<Object[]> updateArgs = ArgumentCaptor.forClass(Object[].class);
        verify(jdbc).update(startsWith("UPDATE task_publication_downstream_creation"), updateArgs.capture());
        assertThat(updateArgs.getValue()[0]).isEqualTo("ads-task-1");
        assertThat(updateArgs.getValue()[1]).isEqualTo("TASK_CREATED");
    }

    @Test
    void duplicateDeliveryOfSameEventDoesNotCreateSecondTask() {
        stubExistingLedgerByEvent("TASK_CREATED", "ads-task-existing", messageDigest());

        var result = service.process(MESSAGE.getBytes(StandardCharsets.UTF_8));

        assertThat(result.disposition()).isEqualTo("DUPLICATE");
        assertThat(result.taskId()).isEqualTo("ads-task-existing");
        verify(taskExecution, never()).createTask(any());
        verifyNoInteractions(transaction);
    }

    /**
     * 重复投递命中终态账本时，必须在<b>事务内</b>确认重试账本。
     *
     * <p>回归：预检查路径从事务外调用，若直接调 {@code markProcessedInTransaction}
     * 会因「没有活动事务」抛 {@code Retry ledger completion must join the business transaction}，
     * 把一次成功的幂等命中误判成处理失败并推进重试次数。</p>
     */
    @Test
    void duplicateDeliveryConfirmsRetryLedgerInsideItsOwnTransaction() {
        stubExistingLedgerByEvent("TASK_CREATED", "ads-task-existing", messageDigest());
        // 让事务模板真正执行回调，从而证明 markProcessedInTransaction 是在事务内被调用的。
        org.mockito.Mockito.doAnswer(invocation -> {
            java.util.function.Consumer<org.springframework.transaction.TransactionStatus> consumer =
                    invocation.getArgument(0);
            consumer.accept(new SimpleTransactionStatus());
            return null;
        }).when(transaction).executeWithoutResult(any());
        var identity = identity();

        var result = service.processClaimed(MESSAGE.getBytes(StandardCharsets.UTF_8), identity, 7L);

        assertThat(result.disposition()).isEqualTo("DUPLICATE");
        assertThat(result.taskId()).isEqualTo("ads-task-existing");
        verify(transaction).executeWithoutResult(any());
        verify(retryService).assertClaimCurrentInTransaction(identity, 7L);
        verify(retryService).markProcessedInTransaction(identity, 7L);
        verify(taskExecution, never()).createTask(any());
    }

    @Test
    void samePublicationWithDifferentEventIdDoesNotCreateSecondTask() {
        stubNoLedgerByEvent();
        stubExistingLedgerByIdentity("TASK_CREATED", "ads-task-existing", messageDigest());

        var result = service.process(MESSAGE.getBytes(StandardCharsets.UTF_8));

        assertThat(result.disposition()).isEqualTo("DUPLICATE");
        assertThat(result.taskId()).isEqualTo("ads-task-existing");
        verify(taskExecution, never()).createTask(any());
    }

    @Test
    void samePublicationOnAnotherDateIsNotDeduplicatedByDate() {
        // 幂等身份是 publicationId，不是日期：另一个 publicationId 必须各自建任务。
        stubLedgerInsertSucceeds();
        stubLedgerTerminalUpdate();
        when(taskExecution.createTask(any())).thenReturn(
                new TaskExecutionService.TaskAssignment("ads-task-2", "attempt-2", 1L, "RUNNING", "req-2"));

        String otherDate = "2026-12-26";
        String otherMessage = MESSAGE
                .replace(PUBLICATION_ID, "publication-dws-002")
                .replace("dws-window://2026-12-31", DwsWindowReference.format(otherDate))
                .replace(WINDOW_VERSION, DwsWindowReference.version(otherDate));

        var result = service.process(otherMessage.getBytes(StandardCharsets.UTF_8));

        assertThat(result.disposition()).isEqualTo(PublicationCommittedDwsAdsService.LEDGER_TASK_CREATED);
        assertThat(result.taskId()).isEqualTo("ads-task-2");
    }

    @Test
    void concurrentConsumerLosingTheInsertRaceIsDuplicateWhenLedgerIsTerminal() {
        when(jdbc.update(startsWith("INSERT INTO task_publication_downstream_creation"), any(Object[].class)))
                .thenThrow(new DuplicateKeyException("duplicate"));
        stubLedgerByEventForUpdate("TASK_CREATED", "ads-task-winner", messageDigest());

        var result = service.process(MESSAGE.getBytes(StandardCharsets.UTF_8));

        assertThat(result.disposition()).isEqualTo("DUPLICATE");
        assertThat(result.taskId()).isEqualTo("ads-task-winner");
        verify(taskExecution, never()).createTask(any());
    }

    @Test
    void nonTerminalLedgerIsNeverAcknowledgedAsDuplicate() {
        // 另一次消费仍在进行（或上次崩溃）：既不建第二个任务，也不得 ACK。
        stubExistingLedgerByEvent("PROCESSING", null, messageDigest());

        assertThatThrownBy(() -> service.process(MESSAGE.getBytes(StandardCharsets.UTF_8)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("PUBLICATION_DOWNSTREAM_LEDGER_NOT_TERMINAL");
        verify(taskExecution, never()).createTask(any());
    }

    @Test
    void taskCreatedButLedgerUpdateFailingRollsBackAndDoesNotAck() {
        stubLedgerInsertSucceeds();
        // 账本未进入终态（影响行数 0）：必须抛异常让事务回滚。
        when(jdbc.update(startsWith("UPDATE task_publication_downstream_creation"), any(Object[].class)))
                .thenReturn(0);
        when(taskExecution.createTask(any())).thenReturn(
                new TaskExecutionService.TaskAssignment("ads-task-1", "attempt-1", 1L, "RUNNING", "req-1"));

        assertThatThrownBy(() -> service.process(MESSAGE.getBytes(StandardCharsets.UTF_8)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("PUBLICATION_DOWNSTREAM_LEDGER_NOT_TERMINAL");
    }

    @Test
    void claimedProcessingCompletesRetryLedgerOnlyAfterLedgerIsTerminal() {
        stubLedgerInsertSucceeds();
        stubLedgerTerminalUpdate();
        when(taskExecution.createTask(any())).thenReturn(
                new TaskExecutionService.TaskAssignment("ads-task-1", "attempt-1", 1L, "RUNNING", "req-1"));
        var identity = identity();

        service.processClaimed(MESSAGE.getBytes(StandardCharsets.UTF_8), identity, 7L);

        verify(retryService).assertClaimCurrentInTransaction(identity, 7L);
        verify(retryService).markProcessedInTransaction(identity, 7L);
    }

    @Test
    void doesNotAckWhenClaimedDeliveryHitsNonTerminalLedger() {
        stubExistingLedgerByEvent("PROCESSING", null, messageDigest());
        var identity = identity();

        assertThatThrownBy(() -> service.processClaimed(
                MESSAGE.getBytes(StandardCharsets.UTF_8), identity, 7L))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("PUBLICATION_DOWNSTREAM_LEDGER_NOT_TERMINAL");
        verify(retryService, never()).markProcessedInTransaction(any(), anyLong());
    }

    @Test
    void rejectsSameEventIdWithDifferentBytes() {
        stubExistingLedgerByEvent("TASK_CREATED", "ads-task-existing", "b".repeat(64));

        assertThatThrownBy(() -> service.process(MESSAGE.getBytes(StandardCharsets.UTF_8)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("EVENT_ID_PAYLOAD_CONFLICT");
        verify(taskExecution, never()).createTask(any());
    }

    @Test
    void failsClosedWhenPipelineIsNotConfigured() {
        service = new PublicationCommittedDwsAdsService(
                new ObjectMapper(), jdbc, transaction, taskExecution, retryService, "", "v1");

        assertThatThrownBy(() -> service.process(MESSAGE.getBytes(StandardCharsets.UTF_8)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("MEITUAN_ORDER_ADS_ROUTE_NOT_CONFIGURED");
        verify(taskExecution, never()).createTask(any());
        verifyNoInteractions(transaction);
    }

    @Test
    void failsClosedWhenPipelineIdIsNotUuid() {
        service = new PublicationCommittedDwsAdsService(
                new ObjectMapper(), jdbc, transaction, taskExecution, retryService, "not-a-uuid", "v1");

        assertThatThrownBy(() -> service.process(MESSAGE.getBytes(StandardCharsets.UTF_8)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("MEITUAN_ORDER_ADS_ROUTE_NOT_CONFIGURED");
    }

    @Test
    void failsClosedWhenWindowRefIsNotCanonical() {
        String message = MESSAGE.replace("dws-window://2026-12-31", "dws-window://2026-02-30");

        assertThatThrownBy(() -> service.process(message.getBytes(StandardCharsets.UTF_8)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("PUBLICATION_DWS_WINDOW_REFERENCE_INVALID");
        verify(taskExecution, never()).createTask(any());
    }

    @Test
    void failsClosedWhenDeclaredDigestDoesNotMatchTheWindow() {
        String message = MESSAGE.replace(WINDOW_VERSION, DwsWindowReference.version("2026-12-26"));

        assertThatThrownBy(() -> service.process(message.getBytes(StandardCharsets.UTF_8)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("PUBLICATION_DWS_WINDOW_DIGEST_MISMATCH");
        verify(taskExecution, never()).createTask(any());
    }

    @Test
    void rejectsOdsSchemaVersionOne() {
        String message = MESSAGE.replace("\"schemaVersion\":2", "\"schemaVersion\":1");

        assertThatThrownBy(() -> service.process(message.getBytes(StandardCharsets.UTF_8)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("PUBLICATION_EVENT_TYPE_OR_VERSION_UNSUPPORTED");
        verifyNoInteractions(taskExecution);
    }

    @Test
    void rejectsNonDwsDataset() {
        String message = MESSAGE.replace(DATASET_ID, "dataset.example.meituan-order");

        assertThatThrownBy(() -> service.process(message.getBytes(StandardCharsets.UTF_8)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("PUBLICATION_DATASET_NOT_MEITUAN_ORDER_DWS");
        verifyNoInteractions(taskExecution);
    }

    @Test
    void rejectsCorrelationIdNotEqualToPublicationId() {
        String message = MESSAGE.replace(
                "\"correlationId\":\"publication-dws-001\"", "\"correlationId\":\"something-else\"");

        assertThatThrownBy(() -> service.process(message.getBytes(StandardCharsets.UTF_8)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("PUBLICATION_CORRELATION_ID_MISMATCH");
        verifyNoInteractions(taskExecution);
    }

    private void stubLedgerInsertSucceeds() {
        when(jdbc.update(startsWith("INSERT INTO task_publication_downstream_creation"), any(Object[].class)))
                .thenReturn(1);
    }

    private void stubLedgerTerminalUpdate() {
        when(jdbc.update(startsWith("UPDATE task_publication_downstream_creation"), any(Object[].class)))
                .thenReturn(1);
    }

    private void stubNoLedgerByEvent() {
        when(jdbc.query(contains("WHERE event_id = ?"), any(RowMapper.class), eq(EVENT_ID)))
                .thenReturn(List.of());
    }

    private void stubExistingLedgerByEvent(String disposition, String taskId, String digest) {
        when(jdbc.query(contains("WHERE event_id = ?"), any(RowMapper.class), eq(EVENT_ID)))
                .thenAnswer(invocation -> List.of(ledgerRow(
                        invocation.getArgument(1), disposition, taskId, digest)));
    }

    private void stubExistingLedgerByIdentity(String disposition, String taskId, String digest) {
        when(jdbc.query(contains("WHERE downstream_task_type = ? AND upstream_publication_id = ?"),
                any(RowMapper.class), eq("MEITUAN_ORDER_ADS_DAILY_METRIC"), eq(PUBLICATION_ID)))
                .thenAnswer(invocation -> List.of(ledgerRow(
                        invocation.getArgument(1), disposition, taskId, digest)));
    }

    private void stubLedgerByEventForUpdate(String disposition, String taskId, String digest) {
        when(jdbc.queryForObject(contains("WHERE event_id = ?"), any(RowMapper.class), eq(EVENT_ID)))
                .thenAnswer(invocation -> ledgerRow(invocation.getArgument(1), disposition, taskId, digest));
    }

    private Object ledgerRow(Object mapperArg, String disposition, String taskId, String digest) {
        @SuppressWarnings("unchecked")
        RowMapper<Object> mapper = (RowMapper<Object>) mapperArg;
        ResultSet rs = mock(ResultSet.class);
        try {
            when(rs.getString("event_id")).thenReturn(EVENT_ID);
            when(rs.getString("message_sha256")).thenReturn(digest);
            when(rs.getString("disposition")).thenReturn(disposition);
            when(rs.getString("task_id")).thenReturn(taskId);
            return mapper.mapRow(rs, 0);
        } catch (java.sql.SQLException exception) {
            throw new IllegalStateException(exception);
        }
    }

    private static TaskExecutionConsumerRetryService.RecordIdentity identity() {
        return new TaskExecutionConsumerRetryService.RecordIdentity(
                "group", "cluster", "topic-id", "topic", 0, 1L, EVENT_ID);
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
