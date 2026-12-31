package com.mtx.dataplatform.taskcontrol.publication;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.ResourceAccessException;

import java.net.SocketTimeoutException;
import java.sql.ResultSet;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * ODS 自动发布触发器的扫描条件与失败语义。
 *
 * <p>重点证明三件事：候选只来自「已成功且仍为 OPEN」的 ODS Task；发布失败不会被写成 COMPLETED；
 * 单条失败不会中断同一轮其它候选。</p>
 */
@ExtendWith(MockitoExtension.class)
class MeituanOdsPublicationTriggerTest {

    private static final String PAYLOAD_REF = "ingestion-record/2bc58ce7-50b3-4d47-8b91-aace0a87fd0b/raw-payload";
    private static final String PAYLOAD_DIGEST = "c".repeat(64);

    @Mock private JdbcTemplate jdbc;
    @Mock private MeituanOdsPublicationClient client;

    private MeituanOdsPublicationTrigger trigger;

    @BeforeEach
    void setUp() {
        trigger = new MeituanOdsPublicationTrigger(jdbc, client, true, Duration.ofSeconds(10));
    }

    @Test
    void disabledTriggerDoesNotScan() {
        MeituanOdsPublicationTrigger disabled = new MeituanOdsPublicationTrigger(
                jdbc, client, false, Duration.ofSeconds(10));

        disabled.publishSucceeded();

        verify(jdbc, never()).query(anyString(), any(RowMapper.class), any(), any(), any());
        verify(client, never()).publish(any());
    }

    @Test
    void candidateSqlOnlySelectsSucceededOpenOdsObservationTasks() throws Exception {
        stubRows();

        trigger.loadCandidates();

        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(jdbc).query(sql.capture(), any(RowMapper.class),
                eq("OPEN"), eq("MEITUAN_ORDER_OBSERVATION"), eq(5));
        assertThat(sql.getValue()).contains("FROM task_ingestion_event_inbox inbox");
        assertThat(sql.getValue()).contains("inbox.disposition = 'TASK_CREATED'");
        assertThat(sql.getValue()).contains("inbox.ods_publication_status = ?");
        assertThat(sql.getValue()).contains("i.status = 'SUCCEEDED'");
        assertThat(sql.getValue()).contains("r.outcome = 'SUCCEEDED'");
        assertThat(sql.getValue()).contains("ORDER BY inbox.ods_publication_attempts ASC");
        assertThat(sql.getValue()).contains("LIMIT ?");
        // 不使用 task_publication_committed_inbox：ODS 发布发生在 DWD Inbox 之前，不能反向依赖它。
        assertThat(sql.getValue()).doesNotContain("task_publication_committed_inbox");
    }

    @Test
    void candidateCarriesIngestionInputReferenceAndDigest() throws Exception {
        stubRows(row("task-ok"));

        List<MeituanOdsPublicationTrigger.Candidate> candidates = trigger.loadCandidates();

        assertThat(candidates).hasSize(1);
        assertThat(candidates.getFirst().inputManifestRef()).isEqualTo(PAYLOAD_REF);
        assertThat(candidates.getFirst().inputManifestDigest()).isEqualTo(PAYLOAD_DIGEST);
    }

    @Test
    void onePublishFailureDoesNotStopLaterCandidates() throws Exception {
        stubRows(row("task-fail"), row("task-ok"));
        doThrow(HttpServerErrorException.create(HttpStatus.INTERNAL_SERVER_ERROR, "err", null, null, null))
                .when(client).publish(candidate("task-fail"));

        trigger.publishSucceeded();

        verify(client).publish(candidate("task-ok"));
        verify(jdbc).update(contains("ods_publication_attempts = ods_publication_attempts + 1"),
                eq(10_000_000L), eq("task-fail"), eq("OPEN"));
        verify(jdbc).update(contains("ods_publication_status = ?"),
                eq("COMPLETED"), eq("task-ok"), eq("OPEN"));
        verify(jdbc, never()).update(contains("ods_publication_status = ?"),
                eq("COMPLETED"), eq("task-fail"), eq("OPEN"));
    }

    @Test
    void timeoutKeepsTaskOpenForLaterRound() throws Exception {
        stubRows(row("task-timeout"));
        doThrow(new ResourceAccessException("read timed out", new SocketTimeoutException()))
                .when(client).publish(any());

        trigger.publishSucceeded();

        verify(jdbc, never()).update(contains("ods_publication_status = ?"),
                eq("COMPLETED"), eq("task-timeout"), eq("OPEN"));
        verify(jdbc).update(contains("ods_publication_attempts = ods_publication_attempts + 1"),
                eq(10_000_000L), eq("task-timeout"), eq("OPEN"));
    }

    @Test
    void successfulPublishMarksCompletedAndDoesNotRetry() throws Exception {
        stubRows(row("task-ok"));

        trigger.publishSucceeded();

        verify(jdbc).update(contains("ods_publication_status = ?"),
                eq("COMPLETED"), eq("task-ok"), eq("OPEN"));
        verify(jdbc, never()).update(contains("ods_publication_attempts = ods_publication_attempts + 1"),
                eq(10_000_000L), eq("task-ok"), eq("OPEN"));
    }

    @Test
    void completeUpdateFailureLeavesTaskOpenForRetry() throws Exception {
        stubRows(row("task-ok"));
        when(jdbc.update(contains("ods_publication_status = ?"),
                eq("COMPLETED"), eq("task-ok"), eq("OPEN")))
                .thenThrow(new DataAccessResourceFailureException("complete failed"));

        trigger.publishSucceeded();

        verify(client).publish(candidate("task-ok"));
        verify(jdbc).update(contains("ods_publication_attempts = ods_publication_attempts + 1"),
                eq(10_000_000L), eq("task-ok"), eq("OPEN"));
    }

    @Test
    void retryMarkFailureDoesNotStopLaterCandidates() throws Exception {
        stubRows(row("task-fail"), row("task-ok"));
        doThrow(HttpServerErrorException.create(HttpStatus.INTERNAL_SERVER_ERROR, "err", null, null, null))
                .when(client).publish(candidate("task-fail"));
        when(jdbc.update(contains("ods_publication_attempts = ods_publication_attempts + 1"),
                eq(10_000_000L), eq("task-fail"), eq("OPEN")))
                .thenThrow(new DataAccessResourceFailureException("retry mark failed"));

        trigger.publishSucceeded();

        verify(client).publish(candidate("task-ok"));
        verify(jdbc).update(contains("ods_publication_status = ?"),
                eq("COMPLETED"), eq("task-ok"), eq("OPEN"));
    }

    @Test
    void publishIsCalledOncePerCandidatePerRound() throws Exception {
        stubRows(row("task-ok"));

        trigger.publishSucceeded();

        verify(client, times(1)).publish(candidate("task-ok"));
    }

    @SafeVarargs
    private void stubRows(ResultSet... rows) throws Exception {
        ResultSet[] captured = rows;
        when(jdbc.query(anyString(), any(RowMapper.class), any(), any(), any())).thenAnswer(invocation -> {
            RowMapper<?> mapper = invocation.getArgument(1);
            List<Object> mapped = new ArrayList<>();
            for (int i = 0; i < captured.length; i++) {
                mapped.add(mapper.mapRow(captured[i], i));
            }
            return mapped;
        });
    }

    private static ResultSet row(String taskId) throws Exception {
        ResultSet resultSet = org.mockito.Mockito.mock(ResultSet.class);
        when(resultSet.getString("task_id")).thenReturn(taskId);
        when(resultSet.getString("attempt_id")).thenReturn("a");
        when(resultSet.getLong("fencing_token")).thenReturn(1L);
        when(resultSet.getString("event_id")).thenReturn("e");
        when(resultSet.getString("pipeline_id")).thenReturn("p");
        when(resultSet.getString("pipeline_version")).thenReturn("v1");
        when(resultSet.getString("raw_payload_ref")).thenReturn(PAYLOAD_REF);
        when(resultSet.getString("payload_sha256")).thenReturn(PAYLOAD_DIGEST);
        return resultSet;
    }

    private static MeituanOdsPublicationTrigger.Candidate candidate(String taskId) {
        return new MeituanOdsPublicationTrigger.Candidate(
                taskId, "a", 1L, "e", "p", "v1", PAYLOAD_REF, PAYLOAD_DIGEST);
    }
}
