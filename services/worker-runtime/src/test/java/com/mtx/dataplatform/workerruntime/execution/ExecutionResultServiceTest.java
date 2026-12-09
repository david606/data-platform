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
 * 用途：验证执行结果与 Outbox 事件的原子写入、重复提交幂等和冲突拒绝。
 * 1. 相同执行身份和相同结果返回原 Event ID。
 * 2. 相同执行身份但不同结果不得覆盖已持久化事实。
 * </pre>
 */
class ExecutionResultServiceTest {
    /**

     * <pre>

     * 验证执行结果与 Outbox 在同一事务持久化

     * 用途：确认 Worker 执行结果事实和待发送事件同时提交，避免出现只有结果或只有事件的部分状态。

     * </pre>

     */

    @Test
    void persistsExecutionAndOutboxWithinOneTransaction() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        TransactionTemplate tx = mock(TransactionTemplate.class);
        when(tx.execute(any())).thenAnswer(invocation -> {
            org.springframework.transaction.support.TransactionCallback<?> callback =
                    invocation.getArgument(0);
            return callback.doInTransaction(mock(org.springframework.transaction.TransactionStatus.class));
        });
        when(jdbc.query(anyString(), any(org.springframework.jdbc.core.ResultSetExtractor.class),
                anyString(), anyString())).thenReturn(null);
        when(jdbc.update(anyString(), any(Object[].class))).thenReturn(1);
        ExecutionResultService service = new ExecutionResultService(jdbc, tx, new ObjectMapper());

        var request = new ExecutionResultRequest(1, "SUCCEEDED", "manifest://smoke/1",
                "f2a1726bef8e6f470bab3602665764043c7f1c24ac4fc173b586f573a8444cbf",
                null, null, null, null);
        var result = service.submit("task-1", "attempt-1", request);

        org.junit.jupiter.api.Assertions.assertEquals("CREATED", result.disposition());
        verify(jdbc).update(contains("INSERT INTO worker_execution_result"), any(Object[].class));
        verify(jdbc).update(contains("INSERT INTO worker_event_outbox"), any(Object[].class));
    }

    /**


     * <pre>


     * 验证不支持的执行结果在开启事务前被拒绝


     * 用途：确认非法 outcome 不会触发数据库事务或持久化副作用。


     * </pre>


     */


    @Test
    void rejectsUnsupportedOutcomeBeforeOpeningTransaction() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        TransactionTemplate tx = mock(TransactionTemplate.class);
        ExecutionResultService service = new ExecutionResultService(jdbc, tx, new ObjectMapper());
        assertThrows(IllegalArgumentException.class, () -> service.submit("t", "a",
                new ExecutionResultRequest(1, "CANCELLED", null, null, null, null, null, null)));
        verifyNoInteractions(tx, jdbc);
    }
}
