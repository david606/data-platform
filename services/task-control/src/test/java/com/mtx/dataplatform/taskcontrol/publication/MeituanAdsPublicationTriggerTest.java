package com.mtx.dataplatform.taskcontrol.publication;

import com.fasterxml.jackson.databind.ObjectMapper;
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
 * ADS 自动发布触发器的扫描条件与失败语义。
 *
 * <p>重点证明五件事：候选只来自「已成功、已被接受且仍为 OPEN」的 ADS Task；
 * 发布失败不会被写成 COMPLETED；单条失败不会中断同一轮其它候选；
 * 进度发现使用唯一键幂等插入，不会把已完成的行重置回 OPEN；
 * 进度状态与 ODS/DWD/DIM/DWS 的语义完全隔离。</p>
 */
@ExtendWith(MockitoExtension.class)
class MeituanAdsPublicationTriggerTest {

    private static final String INPUT_REF = "dws-window://2026-12-23";
    private static final String INPUT_DIGEST = "c".repeat(64);
    private static final String INPUT_REFS_JSON =
            "[{\"ref\":\"" + INPUT_REF + "\",\"version\":\"" + INPUT_DIGEST + "\"}]";

    @Mock private JdbcTemplate jdbc;
    @Mock private MeituanAdsPublicationClient client;

    private MeituanAdsPublicationTrigger trigger;

    @BeforeEach
    void setUp() {
        trigger = new MeituanAdsPublicationTrigger(
                jdbc, new ObjectMapper(), client, true, Duration.ofSeconds(10));
    }

    @Test
    void disabledTriggerDoesNotScanOrSeed() {
        MeituanAdsPublicationTrigger disabled = new MeituanAdsPublicationTrigger(
                jdbc, new ObjectMapper(), client, false, Duration.ofSeconds(10));

        disabled.publishSucceeded();

        verify(jdbc, never()).query(anyString(), any(RowMapper.class), any(), any(), any(), any());
        verify(jdbc, never()).update(anyString(), any(Object[].class));
        verify(client, never()).publish(any());
    }

    @Test
    void candidateSqlOnlySelectsSucceededAcceptedOpenAdsTasks() throws Exception {
        stubRows();

        trigger.loadCandidates();

        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(jdbc).query(sql.capture(), any(RowMapper.class),
                eq(MeituanAdsPublicationTrigger.ADS_DATASET_ID),
                eq("OPEN"),
                eq("MEITUAN_ORDER_ADS_DAILY_METRIC"),
                eq(5));
        String query = sql.getValue();
        assertThat(query).contains("FROM task_ads_publication_progress progress");
        assertThat(query).contains("progress.dataset_id = ?");
        assertThat(query).contains("progress.status = ?");
        assertThat(query).contains("i.task_type = ?");
        assertThat(query).contains("i.status = 'SUCCEEDED'");
        assertThat(query).contains("r.outcome = 'SUCCEEDED'");
        assertThat(query).contains("i.current_attempt_id = progress.attempt_id");
        assertThat(query).contains("ORDER BY progress.attempts ASC");
        assertThat(query).contains("LIMIT ?");
        // 不复用 ODS/DWD/DIM/DWS 的进度语义：ADS 进度有独立状态语义。
        assertThat(query).doesNotContain("task_ingestion_event_inbox");
        assertThat(query).doesNotContain("task_publication_committed_inbox");
        assertThat(query).doesNotContain("task_dim_publication_progress");
        assertThat(query).doesNotContain("task_dws_publication_progress");
        assertThat(query).doesNotContain("ods_publication_status");
        assertThat(query).doesNotContain("dwd_publication_status");
    }

    @Test
    void seedInsertIsIdempotentByTaskAttemptIdentity() {
        trigger.seedMissingProgress();

        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(jdbc).update(sql.capture(), any(Object[].class));
        String statement = sql.getValue();
        assertThat(statement).contains("INSERT INTO task_ads_publication_progress");
        assertThat(statement).contains("SELECT ?, i.task_id, i.current_attempt_id");
        assertThat(statement).contains("WHERE i.task_type = ?");
        assertThat(statement).contains("i.status = 'SUCCEEDED'");
        assertThat(statement).contains("r.outcome = 'SUCCEEDED'");
        // 重复发现必须是空操作：不能把 COMPLETED 重置回 OPEN，也不能清空退避。
        assertThat(statement).contains("ON DUPLICATE KEY UPDATE progress_id = progress_id");
        assertThat(statement).doesNotContain("status = 'OPEN'");
    }

    @Test
    void candidateCarriesDwsWindowInputReferenceAndDigest() throws Exception {
        stubRows(row("task-ok"));

        List<MeituanAdsPublicationTrigger.Candidate> candidates = trigger.loadCandidates();

        assertThat(candidates).hasSize(1);
        assertThat(candidates.getFirst().inputManifestRef()).isEqualTo(INPUT_REF);
        assertThat(candidates.getFirst().inputManifestDigest()).isEqualTo(INPUT_DIGEST);
        assertThat(candidates.getFirst().taskId()).isEqualTo("task-ok");
        assertThat(candidates.getFirst().attemptId()).isEqualTo("a");
        assertThat(candidates.getFirst().fencingToken()).isEqualTo(1L);
    }

    @Test
    void invalidInputRefsAreNotPublishedAndAreBackedOff() throws Exception {
        stubRows(rowWithInputRefs("task-broken", "[]"));

        assertThat(trigger.loadCandidates()).isEmpty();

        verify(client, never()).publish(any());
        verify(jdbc).update(contains("attempts = attempts + 1"),
                eq(10_000_000L), eq("task-broken"), eq("a"), eq("OPEN"));
    }

    @Test
    void onePublishFailureDoesNotStopLaterCandidates() throws Exception {
        stubRows(row("task-fail"), row("task-ok"));
        doThrow(HttpServerErrorException.create(HttpStatus.INTERNAL_SERVER_ERROR, "err", null, null, null))
                .when(client).publish(candidate("task-fail"));

        trigger.publishSucceeded();

        verify(client).publish(candidate("task-ok"));
        verify(jdbc).update(contains("attempts = attempts + 1"),
                eq(10_000_000L), eq("task-fail"), eq("a"), eq("OPEN"));
        verify(jdbc).update(contains("SET status = ?"),
                eq("COMPLETED"), eq("task-ok"), eq("a"), eq("OPEN"));
        verify(jdbc, never()).update(contains("SET status = ?"),
                eq("COMPLETED"), eq("task-fail"), eq("a"), eq("OPEN"));
    }

    @Test
    void timeoutKeepsTaskOpenForLaterRound() throws Exception {
        stubRows(row("task-timeout"));
        doThrow(new ResourceAccessException("read timed out", new SocketTimeoutException()))
                .when(client).publish(any());

        trigger.publishSucceeded();

        verify(jdbc, never()).update(contains("SET status = ?"),
                eq("COMPLETED"), eq("task-timeout"), eq("a"), eq("OPEN"));
        verify(jdbc).update(contains("attempts = attempts + 1"),
                eq(10_000_000L), eq("task-timeout"), eq("a"), eq("OPEN"));
    }

    @Test
    void successfulPublishMarksCompletedAndDoesNotRetry() throws Exception {
        stubRows(row("task-ok"));

        trigger.publishSucceeded();

        verify(jdbc).update(contains("SET status = ?"),
                eq("COMPLETED"), eq("task-ok"), eq("a"), eq("OPEN"));
        verify(jdbc, never()).update(contains("attempts = attempts + 1"),
                eq(10_000_000L), eq("task-ok"), eq("a"), eq("OPEN"));
    }

    @Test
    void completeUpdateFailureLeavesTaskOpenForRetry() throws Exception {
        stubRows(row("task-ok"));
        when(jdbc.update(contains("SET status = ?"),
                eq("COMPLETED"), eq("task-ok"), eq("a"), eq("OPEN")))
                .thenThrow(new DataAccessResourceFailureException("complete failed"));

        trigger.publishSucceeded();

        verify(client).publish(candidate("task-ok"));
        verify(jdbc).update(contains("attempts = attempts + 1"),
                eq(10_000_000L), eq("task-ok"), eq("a"), eq("OPEN"));
    }

    @Test
    void retryMarkFailureDoesNotStopLaterCandidates() throws Exception {
        stubRows(row("task-fail"), row("task-ok"));
        doThrow(HttpServerErrorException.create(HttpStatus.INTERNAL_SERVER_ERROR, "err", null, null, null))
                .when(client).publish(candidate("task-fail"));
        when(jdbc.update(contains("attempts = attempts + 1"),
                eq(10_000_000L), eq("task-fail"), eq("a"), eq("OPEN")))
                .thenThrow(new DataAccessResourceFailureException("retry mark failed"));

        trigger.publishSucceeded();

        verify(client).publish(candidate("task-ok"));
        verify(jdbc).update(contains("SET status = ?"),
                eq("COMPLETED"), eq("task-ok"), eq("a"), eq("OPEN"));
    }

    @Test
    void seedFailureDoesNotStopCandidatePublication() throws Exception {
        when(jdbc.update(contains("INSERT INTO task_ads_publication_progress"), any(Object[].class)))
                .thenThrow(new DataAccessResourceFailureException("seed failed"));
        stubRows(row("task-ok"));

        trigger.publishSucceeded();

        verify(client).publish(candidate("task-ok"));
        verify(jdbc).update(contains("SET status = ?"),
                eq("COMPLETED"), eq("task-ok"), eq("a"), eq("OPEN"));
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
        when(jdbc.query(anyString(), any(RowMapper.class), any(), any(), any(), any()))
                .thenAnswer(invocation -> {
                    RowMapper<?> mapper = invocation.getArgument(1);
                    List<Object> mapped = new ArrayList<>();
                    for (int i = 0; i < captured.length; i++) {
                        mapped.add(mapper.mapRow(captured[i], i));
                    }
                    return mapped;
                });
    }

    private static ResultSet row(String taskId) throws Exception {
        return rowWithInputRefs(taskId, INPUT_REFS_JSON);
    }

    private static ResultSet rowWithInputRefs(String taskId, String inputRefsJson) throws Exception {
        ResultSet resultSet = org.mockito.Mockito.mock(ResultSet.class);
        when(resultSet.getString("task_id")).thenReturn(taskId);
        when(resultSet.getString("attempt_id")).thenReturn("a");
        when(resultSet.getLong("fencing_token")).thenReturn(1L);
        when(resultSet.getString("event_id")).thenReturn("e");
        when(resultSet.getString("pipeline_id")).thenReturn("p");
        when(resultSet.getString("pipeline_version")).thenReturn("v1");
        when(resultSet.getString("input_refs_json")).thenReturn(inputRefsJson);
        return resultSet;
    }

    private static MeituanAdsPublicationTrigger.Candidate candidate(String taskId) {
        return new MeituanAdsPublicationTrigger.Candidate(
                taskId, "a", 1L, "e", "p", "v1", INPUT_REF, INPUT_DIGEST);
    }
}
