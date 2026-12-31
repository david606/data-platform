package com.mtx.dataplatform.taskcontrol.publication;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.taskcontrol.execution.TaskExecutionConsumerRetryService;
import com.mtx.dataplatform.taskcontrol.execution.TaskExecutionService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.ResultSet;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * DWD COMMITTED → DIM 任务的解析、校验与失败关闭约束（不依赖数据库）。
 *
 * <p>重点是「宁可失败也不建一个注定被 Executor 拒绝的任务」：
 * 数据集不是美团 DWD、Pipeline 未配置、ODS 行引用非法、摘要形态非法、
 * correlationId 与 publicationId 不一致，都必须在写账本与建任务之前拒绝。</p>
 */
class PublicationCommittedDwdDimServiceTest {

    private static final String PIPELINE_ID = "203cdb3f-0a84-430a-9973-c227736524e2";
    private static final String DWD_DATASET = "dataset.example.dwd-meituan-order";
    private static final String ODS_ROW_REF =
            "ods-row://ods_meituan_order/5f972a9b0fcd466f8bf94f262fd69644/4a4044c5a81b46ddb063a9b0536f72a8/1/1";
    private static final String DIGEST =
            "377dcee0381a4f25af63323a3214a4adf553e65e289211642e53d4bd393e8c3b";

    private JdbcTemplate jdbc;
    private TransactionTemplate transaction;
    private TaskExecutionService taskExecutionService;
    private TaskExecutionConsumerRetryService retryService;

    @BeforeEach
    void setUp() {
        jdbc = mock(JdbcTemplate.class);
        transaction = mock(TransactionTemplate.class);
        taskExecutionService = mock(TaskExecutionService.class);
        retryService = mock(TaskExecutionConsumerRetryService.class);
    }

    private PublicationCommittedDwdDimService service() {
        return service(PIPELINE_ID, "v1");
    }

    private PublicationCommittedDwdDimService service(String pipelineId, String pipelineVersion) {
        return new PublicationCommittedDwdDimService(
                new ObjectMapper(), jdbc, transaction, taskExecutionService, retryService,
                pipelineId, pipelineVersion);
    }

    @Test
    void rejectsNonDwdDatasetBeforeAnyLedgerOrTaskWork() {
        byte[] message = message("dataset.example.dws-meituan-order-status-daily", ODS_ROW_REF, DIGEST);

        assertThatThrownBy(() -> service().process(message))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("PUBLICATION_DATASET_NOT_MEITUAN_ORDER_DWD");

        verifyNoInteractions(taskExecutionService);
        verify(jdbc, never()).update(anyString(), any(Object[].class));
    }

    @Test
    void rejectsUnconfiguredPipelineIdFailClosed() {
        byte[] message = message(DWD_DATASET, ODS_ROW_REF, DIGEST);

        assertThatThrownBy(() -> service("", "v1").process(message))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("MEITUAN_ORDER_DIM_ROUTE_NOT_CONFIGURED");

        verifyNoInteractions(taskExecutionService);
    }

    @Test
    void rejectsNonUuidPipelineIdFailClosed() {
        byte[] message = message(DWD_DATASET, ODS_ROW_REF, DIGEST);

        assertThatThrownBy(() -> service("not-a-uuid", "v1").process(message))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("MEITUAN_ORDER_DIM_ROUTE_NOT_CONFIGURED");

        verifyNoInteractions(taskExecutionService);
    }

    @Test
    void rejectsMutablePipelineVersionFailClosed() {
        byte[] message = message(DWD_DATASET, ODS_ROW_REF, DIGEST);

        assertThatThrownBy(() -> service(PIPELINE_ID, "latest").process(message))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("MEITUAN_ORDER_DIM_ROUTE_NOT_CONFIGURED");

        verifyNoInteractions(taskExecutionService);
    }

    @Test
    void rejectsOdsRowReferenceOutsideMeituanOrderTable() {
        byte[] message = message(DWD_DATASET, "ods-row://ods_taobao_shangou_order/t/a/1/1", DIGEST);

        assertThatThrownBy(() -> service().process(message))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("PUBLICATION_DIM_ODS_ROW_REFERENCE_INVALID");

        verifyNoInteractions(taskExecutionService);
    }

    @Test
    void rejectsMalformedOdsRowReference() {
        byte[] message = message(DWD_DATASET, "ods-row://ods_meituan_order/t/a", DIGEST);

        assertThatThrownBy(() -> service().process(message))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("PUBLICATION_DIM_ODS_ROW_REFERENCE_INVALID");

        verifyNoInteractions(taskExecutionService);
    }

    @Test
    void rejectsNonHexDigest() {
        byte[] message = message(DWD_DATASET, ODS_ROW_REF, "not-a-sha256");

        assertThatThrownBy(() -> service().process(message))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("PUBLICATION_DIM_INPUT_DIGEST_INVALID");

        verifyNoInteractions(taskExecutionService);
    }

    @Test
    void rejectsVersionTwoPayloadAsVersionThree() {
        // v2 的窗口载荷没有 odsRowRef，不能按 v3 解析。
        byte[] message = message(2, "dataset.example.dws-meituan-order-status-daily",
                ODS_ROW_REF, DIGEST, "p1");

        assertThatThrownBy(() -> service().process(message))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("PUBLICATION_EVENT_TYPE_OR_VERSION_UNSUPPORTED");

        verifyNoInteractions(taskExecutionService);
    }

    @Test
    void rejectsCorrelationIdThatDiffersFromPublicationId() {
        byte[] message = message(3, DWD_DATASET, ODS_ROW_REF, DIGEST, "other");

        assertThatThrownBy(() -> service().process(message))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("PUBLICATION_CORRELATION_ID_MISMATCH");

        verifyNoInteractions(taskExecutionService);
    }

    @Test
    void missingEventIdIsRejected() {
        String json = """
                {"eventType":"dataset.publication.committed","schemaVersion":3,
                 "correlationId":"p1","payload":{
                 "publicationId":"p1","datasetId":"%s","datasetVersionId":"v1",
                 "odsRowRef":"%s","inputManifestDigest":"%s"}}
                """.formatted(DWD_DATASET, ODS_ROW_REF, DIGEST);

        assertThatThrownBy(() -> service().process(json.getBytes(StandardCharsets.UTF_8)))
                .isInstanceOf(IllegalArgumentException.class);

        verifyNoInteractions(taskExecutionService);
    }

    @Test
    void nonUuidEventIdIsRejected() {
        String json = """
                {"eventId":"not-a-uuid","eventType":"dataset.publication.committed","schemaVersion":3,
                 "correlationId":"p1","payload":{
                 "publicationId":"p1","datasetId":"%s","datasetVersionId":"v1",
                 "odsRowRef":"%s","inputManifestDigest":"%s"}}
                """.formatted(DWD_DATASET, ODS_ROW_REF, DIGEST);

        assertThatThrownBy(() -> service().process(json.getBytes(StandardCharsets.UTF_8)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("eventId must be a UUID");

        verifyNoInteractions(taskExecutionService);
    }

    @Test
    void eventIdPayloadConflictIsDetectedFromExistingLedgerRow() {
        String eventId = UUID.randomUUID().toString();
        byte[] message = message(eventId, 3, DWD_DATASET, ODS_ROW_REF, DIGEST, "p1");
        stubLedgerLookupByEventId(eventId, "different-digest", "TASK_CREATED", "existing-task");

        assertThatThrownBy(() -> service().process(message))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("EVENT_ID_PAYLOAD_CONFLICT");

        verifyNoInteractions(taskExecutionService);
    }

    @Test
    void processingLedgerRowIsNeverTreatedAsDuplicate() {
        // 非终态意味着另一次消费正在进行或上次中途崩溃：既不能 ACK，也不能再建任务。
        String eventId = UUID.randomUUID().toString();
        byte[] message = message(eventId, 3, DWD_DATASET, ODS_ROW_REF, DIGEST, "p1");
        stubLedgerLookupByEventId(eventId, sha256(message), "PROCESSING", null);

        assertThatThrownBy(() -> service().process(message))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("PUBLICATION_DIM_LEDGER_NOT_TERMINAL");

        verifyNoInteractions(taskExecutionService);
        verify(retryService, never()).markProcessedInTransaction(any(), anyLong());
    }

    @Test
    void terminalLedgerRowIsReportedAsDuplicateWithoutCreatingTask() {
        String eventId = UUID.randomUUID().toString();
        byte[] message = message(eventId, 3, DWD_DATASET, ODS_ROW_REF, DIGEST, "p1");
        stubLedgerLookupByEventId(eventId, sha256(message), "TASK_CREATED", "existing-task");

        var result = service().process(message);

        assertThat(result.disposition()).isEqualTo("DUPLICATE");
        assertThat(result.taskId()).isEqualTo("existing-task");
        verify(taskExecutionService, never()).createTask(any());
    }

    @Test
    void sameOdsRowRefUnderDifferentPublicationIsDuplicateWithoutSecondTask() {
        // 幂等身份是 (taskType, odsRowRef)：换了 publicationId 但 ODS 行相同 -> 重复。
        String eventId = UUID.randomUUID().toString();
        byte[] message = message(eventId, 3, DWD_DATASET, ODS_ROW_REF, DIGEST, "p1");
        // 第一次按 eventId 查为空；第二次按 (taskType, odsRowRef) 查到已终态行。
        stubLedgerQueries(
                emptyResultSet(),
                ledgerResultSet("other-event", sha256(message), "TASK_CREATED", "first-task"));

        var result = service().process(message);

        assertThat(result.disposition()).isEqualTo("DUPLICATE");
        assertThat(result.taskId()).isEqualTo("first-task");
        verify(taskExecutionService, never()).createTask(any());
    }

    @Test
    void blankBodyIsRejected() {
        assertThatThrownBy(() -> service().process(new byte[0]))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("event body is required");

        verifyNoInteractions(taskExecutionService);
    }

    @Test
    void invalidJsonIsRejected() {
        assertThatThrownBy(() -> service().process("{not-json".getBytes(StandardCharsets.UTF_8)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("PUBLICATION_EVENT_INVALID_JSON");

        verifyNoInteractions(taskExecutionService);
    }

    @Test
    void noTaskIsCreatedWhenRouteIsUnconfigured() {
        byte[] message = message(DWD_DATASET, ODS_ROW_REF, DIGEST);

        assertThatThrownBy(() -> service("", "v1").process(message)).isInstanceOf(IllegalStateException.class);

        verify(taskExecutionService, never()).createTask(any());
        verify(retryService, never()).markProcessedInTransaction(any(), anyLong());
        verify(jdbc, never()).update(anyString(), any(Object[].class));
    }

    /** 让按 eventId 的账本查询返回一行指定状态。 */
    private void stubLedgerLookupByEventId(
            String eventId, String messageSha256, String disposition, String taskId) {
        stubLedgerQueries(ledgerResultSet(eventId, messageSha256, disposition, taskId));
    }

    /** 让连续的账本查询依次返回给定的 ResultSet（每个 ResultSet 表示零行或一行）。 */
    @SuppressWarnings("unchecked")
    private void stubLedgerQueries(ResultSet... resultSets) {
        var stub = when(jdbc.query(anyString(), any(RowMapper.class), any(Object[].class)));
        if (resultSets.length == 1) {
            stub.thenAnswer(invocation -> mapAll(resultSets[0], invocation.getArgument(1)));
        } else {
            var ongoing = stub.thenAnswer(invocation -> mapAll(resultSets[0], invocation.getArgument(1)));
            for (int i = 1; i < resultSets.length; i++) {
                final ResultSet next = resultSets[i];
                ongoing = ongoing.thenAnswer(invocation -> mapAll(next, invocation.getArgument(1)));
            }
        }
    }

    private static List<?> mapAll(ResultSet rs, RowMapper<?> mapper) throws java.sql.SQLException {
        return rs == EMPTY ? List.of() : List.of(mapper.mapRow(rs, 0));
    }

    private static ResultSet emptyResultSet() {
        return EMPTY;
    }

    /** 用真实 RowMapper 读取的列构造单行 ResultSet 替身。 */
    private static ResultSet ledgerResultSet(
            String eventId, String messageSha256, String disposition, String taskId) {
        try {
            return buildLedgerResultSet(eventId, messageSha256, disposition, taskId);
        } catch (java.sql.SQLException exception) {
            throw new IllegalStateException(exception);
        }
    }

    private static ResultSet buildLedgerResultSet(
            String eventId, String messageSha256, String disposition, String taskId)
            throws java.sql.SQLException {
        ResultSet rs = mock(ResultSet.class);
        when(rs.getString("event_id")).thenReturn(eventId);
        when(rs.getString("message_sha256")).thenReturn(messageSha256);
        when(rs.getString("disposition")).thenReturn(disposition);
        when(rs.getString("task_id")).thenReturn(taskId);
        return rs;
    }

    /** 零行哨兵：与真实 ResultSet 区分，供 mapAll 判定。 */
    private static final ResultSet EMPTY = mock(ResultSet.class);

    private static byte[] message(String datasetId, String odsRowRef, String digest) {
        return message(UUID.randomUUID().toString(), 3, datasetId, odsRowRef, digest, "p1");
    }

    private static byte[] message(int schemaVersion, String datasetId, String odsRowRef,
                                  String digest, String correlationId) {
        return message(UUID.randomUUID().toString(), schemaVersion, datasetId, odsRowRef,
                digest, correlationId);
    }

    private static byte[] message(String eventId, int schemaVersion, String datasetId,
                                  String odsRowRef, String digest, String correlationId) {
        String json = """
                {"eventId":"%s","eventType":"dataset.publication.committed","schemaVersion":%d,
                 "correlationId":"%s","payload":{
                 "publicationId":"p1","datasetId":"%s","datasetVersionId":"v1",
                 "odsRowRef":"%s","inputManifestDigest":"%s"}}
                """.formatted(eventId, schemaVersion, correlationId, datasetId, odsRowRef, digest);
        return json.getBytes(StandardCharsets.UTF_8);
    }

    private static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (Exception exception) {
            throw new IllegalStateException(exception);
        }
    }
}
