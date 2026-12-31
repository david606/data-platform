package com.mtx.dataplatform.platformmanagement.publication;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.ResultSetExtractor;
import org.springframework.jdbc.core.RowMapper;

import java.sql.ResultSet;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.startsWith;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class MeituanOdsDwdTriggerOutboxWriterTest {

    private static final String PUBLICATION_ID = "mt-dwd-publication-001";
    private static final String DATASET_ID = "dataset.example.meituan-order";
    private static final String VERSION_ID = "version-1";
    private static final String INTENT_ID = "intent-1";

    @Mock private JdbcTemplate jdbc;
    private MeituanOdsDwdTriggerOutboxWriter writer;

    @BeforeEach
    void setUp() {
        writer = new MeituanOdsDwdTriggerOutboxWriter(
                jdbc, new ObjectMapper().registerModule(new JavaTimeModule()),
                MeituanOdsDwdTriggerOutboxWriter.DEFAULT_TOPIC);
    }

    @Test
    void writesOutboxWhenClaimFactsAreComplete() throws Exception {
        stubClaim("ods-task-1", "ods-attempt-1", 1L, 1L, 1L);
        when(jdbc.queryForObject(eq("SELECT UTC_TIMESTAMP(6)"), any(RowMapper.class)))
                .thenReturn(Instant.parse("2026-12-31T01:00:00Z"));
        when(jdbc.update(startsWith("INSERT INTO dataset_publication_event_outbox"), any(Object[].class)))
                .thenReturn(1);

        writer.enqueueIfMeituanOrderOds(PUBLICATION_ID, DATASET_ID, VERSION_ID, INTENT_ID);

        verify(jdbc).update(startsWith("INSERT INTO dataset_publication_event_outbox"), any(Object[].class));
    }

    @Test
    void skipsNonMeituanDatasetsWithoutReadingClaim() {
        writer.enqueueIfMeituanOrderOds(PUBLICATION_ID, "dataset.example.other", VERSION_ID, INTENT_ID);
        verify(jdbc, never()).query(anyString(), any(ResultSetExtractor.class), any());
        verify(jdbc, never()).update(anyString(), any(Object[].class));
    }

    @Test
    void failsClosedWhenWriteIntentOrManifestIsMissing() throws Exception {
        stubMissingClaim();
        assertThatThrownBy(() -> writer.enqueueIfMeituanOrderOds(
                PUBLICATION_ID, DATASET_ID, VERSION_ID, INTENT_ID))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining(MeituanOdsDwdTriggerOutboxWriter.ODS_CLAIM_FACTS_INCOMPLETE);
        verify(jdbc, never()).update(startsWith("INSERT INTO dataset_publication_event_outbox"), any(Object[].class));
    }

    @Test
    void failsClosedWhenClaimGenerationIsMissing() throws Exception {
        stubClaim("ods-task-1", "ods-attempt-1", 1L, null, 1L);
        assertIncomplete();
    }

    @Test
    void failsClosedWhenMemberCountIsNotOne() throws Exception {
        stubClaim("ods-task-1", "ods-attempt-1", 1L, 1L, 2L);
        assertIncomplete();
    }

    @Test
    void failsClosedWhenTaskIdIsBlank() throws Exception {
        stubClaim("  ", "ods-attempt-1", 1L, 1L, 1L);
        assertIncomplete();
    }

    @Test
    void failsClosedWhenFencingTokenIsInvalid() throws Exception {
        stubClaim("ods-task-1", "ods-attempt-1", 0L, 1L, 1L);
        assertIncomplete();
    }

    private void assertIncomplete() {
        assertThatThrownBy(() -> writer.enqueueIfMeituanOrderOds(
                PUBLICATION_ID, DATASET_ID, VERSION_ID, INTENT_ID))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining(MeituanOdsDwdTriggerOutboxWriter.ODS_CLAIM_FACTS_INCOMPLETE);
        verify(jdbc, never()).update(startsWith("INSERT INTO dataset_publication_event_outbox"), any(Object[].class));
    }

    private void stubMissingClaim() throws Exception {
        when(jdbc.query(contains("FROM dataset_write_intent"), any(ResultSetExtractor.class), eq(INTENT_ID)))
                .thenAnswer(invocation -> {
                    ResultSetExtractor<?> extractor = invocation.getArgument(1);
                    ResultSet rs = mock(ResultSet.class);
                    when(rs.next()).thenReturn(false);
                    return extractor.extractData(rs);
                });
    }

    private void stubClaim(
            String taskId, String attemptId, Long fencingToken, Long claimGeneration, Long memberCount)
            throws Exception {
        when(jdbc.query(contains("FROM dataset_write_intent"), any(ResultSetExtractor.class), eq(INTENT_ID)))
                .thenAnswer(invocation -> {
                    ResultSetExtractor<?> extractor = invocation.getArgument(1);
                    ResultSet rs = mock(ResultSet.class);
                    when(rs.next()).thenReturn(true);
                    when(rs.getString("task_id")).thenReturn(taskId);
                    when(rs.getString("attempt_id")).thenReturn(attemptId);
                    when(rs.getObject("fencing_token", Long.class)).thenReturn(fencingToken);
                    when(rs.getObject("claim_generation", Long.class)).thenReturn(claimGeneration);
                    when(rs.getObject("member_count", Long.class)).thenReturn(memberCount);
                    return extractor.extractData(rs);
                });
    }
}
