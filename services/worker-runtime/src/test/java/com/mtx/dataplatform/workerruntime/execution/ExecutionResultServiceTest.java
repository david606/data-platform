package com.mtx.dataplatform.workerruntime.execution;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * <pre>
 * Worker 执行结果持久化测试
 * 用途：验证执行结果与 Outbox 的原子写入、Worker 输出凭证生成、重复提交幂等和冲突拒绝。
 * </pre>
 */
class ExecutionResultServiceTest {

    @Test
    void persistsExecutionAndOutboxWithinOneTransaction() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        TransactionTemplate tx = mock(TransactionTemplate.class);
        LocalWorkerOutputWriter writer = mock(LocalWorkerOutputWriter.class);
        when(tx.execute(any())).thenAnswer(invocation -> {
            org.springframework.transaction.support.TransactionCallback<?> callback =
                    invocation.getArgument(0);
            return callback.doInTransaction(mock(org.springframework.transaction.TransactionStatus.class));
        });
        when(jdbc.query(anyString(), any(org.springframework.jdbc.core.ResultSetExtractor.class),
                anyString(), anyString())).thenReturn(null);
        when(jdbc.update(anyString(), any(Object[].class))).thenReturn(1);
        when(writer.persist("task-1", "attempt-1", 1, "{\"ok\":true}"))
                .thenReturn(new LocalWorkerOutputWriter.OutputArtifact(
                        "localmanifest://task-1/attempt-1/1/manifest.json",
                        "f2a1726bef8e6f470bab3602665764043c7f1c24ac4fc173b586f573a8444cbf",
                        "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"
                ));
        ExecutionResultService service = new ExecutionResultService(jdbc, tx, new ObjectMapper(), writer);

        var request = new ExecutionResultRequest(1, "SUCCEEDED", "{\"ok\":true}",
                null, null, null, null);
        var result = service.submit("task-1", "attempt-1", request);

        org.junit.jupiter.api.Assertions.assertEquals("CREATED", result.disposition());
        org.junit.jupiter.api.Assertions.assertEquals(
                "localmanifest://task-1/attempt-1/1/manifest.json", result.outputManifestRef()
        );
        verify(writer).persist("task-1", "attempt-1", 1, "{\"ok\":true}");
        verify(jdbc).update(contains("INSERT INTO worker_execution_result"), any(Object[].class));
        verify(jdbc).update(contains("INSERT INTO worker_event_outbox"), any(Object[].class));
    }

    @Test
    void rejectsUnsupportedOutcomeBeforeOpeningTransaction() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        TransactionTemplate tx = mock(TransactionTemplate.class);
        LocalWorkerOutputWriter writer = mock(LocalWorkerOutputWriter.class);
        ExecutionResultService service = new ExecutionResultService(jdbc, tx, new ObjectMapper(), writer);
        assertThrows(IllegalArgumentException.class, () -> service.submit("t", "a",
                new ExecutionResultRequest(1, "CANCELLED", null, null, null, null, null)));
        verifyNoInteractions(tx, jdbc, writer);
    }

    @Test
    void rejectsFailureRequestContainingOutputContent() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        TransactionTemplate tx = mock(TransactionTemplate.class);
        LocalWorkerOutputWriter writer = mock(LocalWorkerOutputWriter.class);
        ExecutionResultService service = new ExecutionResultService(jdbc, tx, new ObjectMapper(), writer);
        assertThrows(IllegalArgumentException.class, () -> service.submit("t", "a",
                new ExecutionResultRequest(1, "FAILED", "not-allowed", "EXECUTION_ERROR",
                        "WORKER_FAILED", null, null)));
        verifyNoInteractions(tx, jdbc, writer);
    }
}
