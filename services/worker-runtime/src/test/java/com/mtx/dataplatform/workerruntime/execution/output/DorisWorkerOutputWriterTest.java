package com.mtx.dataplatform.workerruntime.execution.output;

import com.mtx.dataplatform.workerruntime.execution.WorkerOutputWriter;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class DorisWorkerOutputWriterTest {

    private static final String INSERT_SQL = """
            INSERT INTO data_platform_poc.poc_events (
                task_id,
                attempt_id,
                fencing_token,
                claim_generation,
                output_content
            ) VALUES (?, ?, ?, ?, ?)
            """;
    private static final String SELECT_SQL = """
            SELECT output_content
            FROM data_platform_poc.poc_events
            WHERE task_id = ?
              AND attempt_id = ?
              AND fencing_token = ?
              AND claim_generation = ?
            """;

    @Test
    void bindsInsertSqlAndFiveParameters() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.update(anyString(), any(), any(), any(), any(), any())).thenReturn(1);
        DorisWorkerOutputWriter writer = new DorisWorkerOutputWriter(jdbc);
        String content = "{\"b\": 1, \"a\": 2}";

        DorisWorkerOutputWriter.PhysicalOutput written = writer.write("task-1", "attempt-1", 7, 1, content);

        assertThat(DorisWorkerOutputWriter.INSERT_SQL).isEqualTo(INSERT_SQL);
        assertThat(written.physicalLocator())
                .isEqualTo("doris://data_platform_poc/poc_events/task-1/attempt-1/7/1");
        verify(jdbc).update(eq(INSERT_SQL), eq("task-1"), eq("attempt-1"), eq(7L), eq(1L), eq(content));
    }

    @Test
    void passesOutputContentThroughUnchanged() {
        JdbcTemplate jdbc = successfulJdbc();
        DorisWorkerOutputWriter writer = new DorisWorkerOutputWriter(jdbc);
        String content = " { \"z\" : 1,\n\"a\" : [2, 1] } ";

        writer.write("task-1", "attempt-1", 7, 1, content);

        verify(jdbc).update(eq(INSERT_SQL), eq("task-1"), eq("attempt-1"), eq(7L), eq(1L), eq(content));
    }

    @Test
    void countsUtf8BytesForMultibyteContent() {
        JdbcTemplate jdbc = successfulJdbc();
        DorisWorkerOutputWriter writer = new DorisWorkerOutputWriter(jdbc);
        String content = "中";

        DorisWorkerOutputWriter.PhysicalOutput written = writer.write("task-1", "attempt-1", 7, 1, content);

        assertThat(content).hasSize(1);
        assertThat(written.contentSizeBytes()).isEqualTo(3);
        verify(jdbc).update(eq(INSERT_SQL), eq("task-1"), eq("attempt-1"), eq(7L), eq(1L), eq(content));
    }

    @Test
    void rejectsMultibyteContentWhoseByteLengthExceedsTheLimitBeforeJdbc() {
        JdbcTemplate jdbc = successfulJdbc();
        DorisWorkerOutputWriter writer = new DorisWorkerOutputWriter(jdbc);
        String content = "中".repeat((DorisWorkerOutputWriter.MAX_CONTENT_BYTES / 3) + 1);

        assertThat(content.length()).isLessThan(DorisWorkerOutputWriter.MAX_CONTENT_BYTES);
        assertThat(content.getBytes(StandardCharsets.UTF_8).length)
                .isGreaterThan(DorisWorkerOutputWriter.MAX_CONTENT_BYTES);
        assertThatThrownBy(() -> writer.write("task-1", "attempt-1", 7, 1, content))
                .isInstanceOf(IllegalArgumentException.class);
        verify(jdbc, never()).update(anyString(), any(), any(), any(), any(), any());
    }

    @Test
    void acceptsContentAtExactByteLimit() {
        assertThat(DorisWorkerOutputWriter.MAX_CONTENT_BYTES).isEqualTo(10_485_760);
        JdbcTemplate jdbc = successfulJdbc();
        DorisWorkerOutputWriter writer = new DorisWorkerOutputWriter(jdbc);
        String content = "a".repeat(10_485_760);

        DorisWorkerOutputWriter.PhysicalOutput written = writer.write("task-1", "attempt-1", 7, 1, content);

        assertThat(written.contentSizeBytes()).isEqualTo(10_485_760);
        verify(jdbc).update(eq(INSERT_SQL), eq("task-1"), eq("attempt-1"), eq(7L), eq(1L), eq(content));
    }

    @Test
    void rejectsContentLargerThanByteLimitBeforeJdbc() {
        JdbcTemplate jdbc = successfulJdbc();
        DorisWorkerOutputWriter writer = new DorisWorkerOutputWriter(jdbc);
        String content = "a".repeat(10_485_761);

        assertThatThrownBy(() -> writer.write("task-1", "attempt-1", 7, 1, content))
                .isInstanceOf(IllegalArgumentException.class);
        verify(jdbc, never()).update(anyString(), any(), any(), any(), any(), any());
    }

    @Test
    void rejectsIllegalIdentityLengths() {
        JdbcTemplate jdbc = successfulJdbc();
        DorisWorkerOutputWriter writer = new DorisWorkerOutputWriter(jdbc);

        assertThatThrownBy(() -> writer.write(null, "attempt-1", 7, 1, "x"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> writer.write("", "attempt-1", 7, 1, "x"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> writer.write("a".repeat(129), "attempt-1", 7, 1, "x"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> writer.write("task-1", null, 7, 1, "x"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> writer.write("task-1", "", 7, 1, "x"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> writer.write("task-1", "b".repeat(129), 7, 1, "x"))
                .isInstanceOf(IllegalArgumentException.class);
        verify(jdbc, never()).update(anyString(), any(), any(), any(), any(), any());
    }

    @Test
    void acceptsIdentityAt128Characters() {
        JdbcTemplate jdbc = successfulJdbc();
        DorisWorkerOutputWriter writer = new DorisWorkerOutputWriter(jdbc);
        String taskId = "t".repeat(128);
        String attemptId = "a".repeat(128);

        DorisWorkerOutputWriter.PhysicalOutput written = writer.write(taskId, attemptId, 7, 1, "x");

        assertThat(written.physicalLocator()).contains(taskId).contains(attemptId);
        verify(jdbc).update(eq(INSERT_SQL), eq(taskId), eq(attemptId), eq(7L), eq(1L), eq("x"));
    }

    @Test
    void rejectsUnsafeIdentityCharacters() {
        JdbcTemplate jdbc = successfulJdbc();
        DorisWorkerOutputWriter writer = new DorisWorkerOutputWriter(jdbc);

        assertThatThrownBy(() -> writer.write("task/1", "attempt-1", 7, 1, "x"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> writer.write("task-1", "attempt 1", 7, 1, "x"))
                .isInstanceOf(IllegalArgumentException.class);
        verify(jdbc, never()).update(anyString(), any(), any(), any(), any(), any());
    }

    @Test
    void rejectsNonPositiveFencingToken() {
        JdbcTemplate jdbc = successfulJdbc();
        DorisWorkerOutputWriter writer = new DorisWorkerOutputWriter(jdbc);

        assertThatThrownBy(() -> writer.write("task-1", "attempt-1", 0, 1, "x"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> writer.write("task-1", "attempt-1", -1, 1, "x"))
                .isInstanceOf(IllegalArgumentException.class);
        verify(jdbc, never()).update(anyString(), any(), any(), any(), any(), any());
    }

    @Test
    void rejectsNonPositiveClaimGeneration() {
        JdbcTemplate jdbc = successfulJdbc();
        DorisWorkerOutputWriter writer = new DorisWorkerOutputWriter(jdbc);

        assertThatThrownBy(() -> writer.write("task-1", "attempt-1", 7, 0, "x"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> writer.write("task-1", "attempt-1", 7, -1, "x"))
                .isInstanceOf(IllegalArgumentException.class);
        verify(jdbc, never()).update(anyString(), any(), any(), any(), any(), any());
    }

    @Test
    void rejectsNullOutputContent() {
        JdbcTemplate jdbc = successfulJdbc();
        DorisWorkerOutputWriter writer = new DorisWorkerOutputWriter(jdbc);

        assertThatThrownBy(() -> writer.write("task-1", "attempt-1", 7, 1, null))
                .isInstanceOf(IllegalArgumentException.class);
        verify(jdbc, never()).update(anyString(), any(), any(), any(), any(), any());
    }

    @Test
    void propagatesJdbcFailures() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        DataAccessResourceFailureException failure = new DataAccessResourceFailureException("doris write failed");
        when(jdbc.update(anyString(), any(), any(), any(), any(), any())).thenThrow(failure);
        DorisWorkerOutputWriter writer = new DorisWorkerOutputWriter(jdbc);

        assertThatThrownBy(() -> writer.write("task-1", "attempt-1", 7, 1, "x")).isSameAs(failure);
    }

    @Test
    void keepsLocatorStableForTheSameIdentity() {
        JdbcTemplate jdbc = successfulJdbc();
        DorisWorkerOutputWriter writer = new DorisWorkerOutputWriter(jdbc);

        DorisWorkerOutputWriter.PhysicalOutput first = writer.write("task-1", "attempt-1", 7, 1, "one");
        DorisWorkerOutputWriter.PhysicalOutput retry = writer.write("task-1", "attempt-1", 7, 1, "two");
        DorisWorkerOutputWriter.PhysicalOutput otherGeneration = writer.write("task-1", "attempt-1", 7, 2, "one");

        assertThat(retry.physicalLocator()).isEqualTo(first.physicalLocator());
        assertThat(first.physicalLocator())
                .isEqualTo("doris://data_platform_poc/poc_events/task-1/attempt-1/7/1")
                .doesNotContain("jdbc:", "192.168.0.198", "root", "@");
        assertThat(otherGeneration.physicalLocator()).isNotEqualTo(first.physicalLocator());
        assertThat(writer).isNotInstanceOf(WorkerOutputWriter.class);
    }

    @Test
    void readsRawContentByAllFourIdentityFields() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        String content = "{\"b\": 2, \"a\": 1, \"note\": \"中文\"}";
        when(jdbc.query(eq(SELECT_SQL), anyRowMapper(), eq("task-1"), eq("attempt-1"), eq(7L), eq(1L)))
                .thenReturn(List.of(content));
        DorisWorkerOutputWriter writer = new DorisWorkerOutputWriter(jdbc);

        DorisWorkerOutputWriter.OutputRead read = writer.readOutputContent("task-1", "attempt-1", 7, 1);

        assertThat(DorisWorkerOutputWriter.SELECT_SQL).isEqualTo(SELECT_SQL);
        assertThat(read.present()).isTrue();
        assertThat(read.outputContent()).isEqualTo(content);
        verify(jdbc).query(eq(SELECT_SQL), anyRowMapper(), eq("task-1"), eq("attempt-1"), eq(7L), eq(1L));
        verify(jdbc, never()).update(anyString(), any(), any(), any(), any(), any());
    }

    @Test
    void returnsNotFoundWhenTheFullIdentityHasNoRow() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.query(eq(SELECT_SQL), anyRowMapper(), eq("task-1"), eq("attempt-1"), eq(7L), eq(1L)))
                .thenReturn(List.of());
        DorisWorkerOutputWriter writer = new DorisWorkerOutputWriter(jdbc);

        DorisWorkerOutputWriter.OutputRead read = writer.readOutputContent("task-1", "attempt-1", 7, 1);

        assertThat(read.present()).isFalse();
        assertThat(read.outputContent()).isNull();
        verify(jdbc, never()).update(anyString(), any(), any(), any(), any(), any());
    }

    @Test
    void rejectsMultipleRowsInsteadOfChoosingOne() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.query(eq(SELECT_SQL), anyRowMapper(), eq("task-1"), eq("attempt-1"), eq(7L), eq(1L)))
                .thenReturn(List.of("one", "two"));
        DorisWorkerOutputWriter writer = new DorisWorkerOutputWriter(jdbc);

        assertThatThrownBy(() -> writer.readOutputContent("task-1", "attempt-1", 7, 1))
                .isInstanceOf(DorisWorkerOutputWriter.AmbiguousOutputException.class)
                .hasMessage("DORIS_OUTPUT_RESULT_AMBIGUOUS");
        verify(jdbc, never()).update(anyString(), any(), any(), any(), any(), any());
    }

    @Test
    void propagatesReadFailures() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        DataAccessResourceFailureException failure = new DataAccessResourceFailureException("doris read failed");
        when(jdbc.query(eq(SELECT_SQL), anyRowMapper(), eq("task-1"), eq("attempt-1"), eq(7L), eq(1L)))
                .thenThrow(failure);
        DorisWorkerOutputWriter writer = new DorisWorkerOutputWriter(jdbc);

        assertThatThrownBy(() -> writer.readOutputContent("task-1", "attempt-1", 7, 1)).isSameAs(failure);
        verify(jdbc, never()).update(anyString(), any(), any(), any(), any(), any());
    }

    @SuppressWarnings("unchecked")
    private static RowMapper<String> anyRowMapper() {
        return any(RowMapper.class);
    }

    private static JdbcTemplate successfulJdbc() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.update(anyString(), any(), any(), any(), any(), any())).thenReturn(1);
        return jdbc;
    }
}
