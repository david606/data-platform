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

@ExtendWith(MockitoExtension.class)
class MeituanDwdPublicationTriggerTest {

    private static final String DIGEST = "c".repeat(64);
    private static final String INPUT_JSON =
            "[{\"ref\":\"ods-row://ods_meituan_order/t/a/1/1\",\"version\":\"" + DIGEST + "\"}]";

    @Mock private JdbcTemplate jdbc;
    @Mock private MeituanDwdPublicationClient client;

    private MeituanDwdPublicationTrigger trigger;

    @BeforeEach
    void setUp() {
        trigger = new MeituanDwdPublicationTrigger(
                jdbc, new ObjectMapper(), client, true, Duration.ofSeconds(10));
    }

    @Test
    void disabledTriggerDoesNotScan() {
        MeituanDwdPublicationTrigger disabled = new MeituanDwdPublicationTrigger(
                jdbc, new ObjectMapper(), client, false, Duration.ofSeconds(10));
        disabled.publishSucceeded();
        verify(jdbc, never()).query(anyString(), any(RowMapper.class), any(), any(), any());
        verify(client, never()).publish(any());
    }

    @Test
    void candidateSqlJoinsInboxAndExcludesCompleted() throws Exception {
        stubRows();

        trigger.loadCandidates();

        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(jdbc).query(sql.capture(), any(RowMapper.class),
                eq("OPEN"), eq(PublicationCommittedService.DWD_TASK_TYPE), eq(5));
        assertThat(sql.getValue()).contains("FROM task_publication_committed_inbox inbox");
        assertThat(sql.getValue()).contains("inbox.disposition = 'TASK_CREATED'");
        assertThat(sql.getValue()).contains("inbox.dwd_publication_status = ?");
        assertThat(sql.getValue()).contains("ORDER BY inbox.dwd_publication_attempts ASC");
        assertThat(sql.getValue()).contains("LIMIT ?");
        assertThat(sql.getValue()).doesNotContain("i.created_at >");
    }

    @Test
    void onePublishFailureDoesNotStopLaterCandidates() throws Exception {
        stubRows(row("task-fail", INPUT_JSON), row("task-ok", INPUT_JSON));
        doThrow(HttpServerErrorException.create(HttpStatus.INTERNAL_SERVER_ERROR, "err", null, null, null))
                .when(client).publish(candidate("task-fail"));

        trigger.publishSucceeded();

        verify(client).publish(candidate("task-ok"));
        verify(jdbc).update(contains("dwd_publication_attempts = dwd_publication_attempts + 1"),
                eq(10_000_000L), eq("task-fail"), eq("OPEN"));
        verify(jdbc).update(contains("dwd_publication_status = ?"),
                eq("COMPLETED"), eq("task-ok"), eq("OPEN"));
    }

    @Test
    void timeoutLeavesTaskOpenForLaterRound() throws Exception {
        stubRows(row("task-timeout", INPUT_JSON));
        doThrow(new ResourceAccessException("read timed out", new SocketTimeoutException()))
                .when(client).publish(any());

        trigger.publishSucceeded();

        verify(jdbc, never()).update(contains("dwd_publication_status = ?"),
                eq("COMPLETED"), eq("task-timeout"), eq("OPEN"));
        verify(jdbc).update(contains("dwd_publication_attempts = dwd_publication_attempts + 1"),
                eq(10_000_000L), eq("task-timeout"), eq("OPEN"));
    }

    @Test
    void corruptInputRefsDoNotAbortTheRound() throws Exception {
        stubRows(row("bad", "not-json"), row("task-ok", INPUT_JSON));

        trigger.publishSucceeded();

        verify(client, times(1)).publish(any());
        verify(client).publish(candidate("task-ok"));
        verify(jdbc).update(contains("dwd_publication_attempts = dwd_publication_attempts + 1"),
                eq(10_000_000L), eq("bad"), eq("OPEN"));
    }

    @Test
    void successfulPublishMarksCompletedAndDoesNotRetry() throws Exception {
        stubRows(row("task-ok", INPUT_JSON));

        trigger.publishSucceeded();

        verify(jdbc).update(contains("dwd_publication_status = ?"),
                eq("COMPLETED"), eq("task-ok"), eq("OPEN"));
        verify(jdbc, never()).update(contains("dwd_publication_attempts = dwd_publication_attempts + 1"),
                eq(10_000_000L), eq("task-ok"), eq("OPEN"));
    }

    @Test
    void completeUpdateFailureDoesNotMarkCompletedAndLeavesRetryOpen() throws Exception {
        stubRows(row("task-ok", INPUT_JSON));
        when(jdbc.update(contains("dwd_publication_status = ?"),
                eq("COMPLETED"), eq("task-ok"), eq("OPEN")))
                .thenThrow(new DataAccessResourceFailureException("complete failed"));

        trigger.publishSucceeded();

        verify(client).publish(candidate("task-ok"));
        verify(jdbc).update(contains("dwd_publication_attempts = dwd_publication_attempts + 1"),
                eq(10_000_000L), eq("task-ok"), eq("OPEN"));
    }

    @Test
    void retryMarkFailureDoesNotStopLaterCandidates() throws Exception {
        stubRows(row("task-fail", INPUT_JSON), row("task-ok", INPUT_JSON));
        doThrow(HttpServerErrorException.create(HttpStatus.INTERNAL_SERVER_ERROR, "err", null, null, null))
                .when(client).publish(candidate("task-fail"));
        when(jdbc.update(contains("dwd_publication_attempts = dwd_publication_attempts + 1"),
                eq(10_000_000L), eq("task-fail"), eq("OPEN")))
                .thenThrow(new DataAccessResourceFailureException("retry mark failed"));

        trigger.publishSucceeded();

        verify(client).publish(candidate("task-ok"));
        verify(jdbc).update(contains("dwd_publication_status = ?"),
                eq("COMPLETED"), eq("task-ok"), eq("OPEN"));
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

    private static ResultSet row(String taskId, String inputJson) throws Exception {
        ResultSet resultSet = org.mockito.Mockito.mock(ResultSet.class);
        when(resultSet.getString("task_id")).thenReturn(taskId);
        when(resultSet.getString("attempt_id")).thenReturn("a");
        when(resultSet.getLong("fencing_token")).thenReturn(1L);
        when(resultSet.getString("event_id")).thenReturn("e");
        when(resultSet.getString("pipeline_id")).thenReturn("p");
        when(resultSet.getString("pipeline_version")).thenReturn("v1");
        when(resultSet.getString("input_refs_json")).thenReturn(inputJson);
        return resultSet;
    }

    private static MeituanDwdPublicationTrigger.Candidate candidate(String taskId) {
        return new MeituanDwdPublicationTrigger.Candidate(
                taskId, "a", 1L, "e", "p", "v1",
                "ods-row://ods_meituan_order/t/a/1/1", DIGEST);
    }
}
