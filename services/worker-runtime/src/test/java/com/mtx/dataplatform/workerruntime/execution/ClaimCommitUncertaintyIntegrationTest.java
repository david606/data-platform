package com.mtx.dataplatform.workerruntime.execution;

import com.mtx.dataplatform.workerruntime.DisableWorkerRunner;
import com.mtx.dataplatform.workerruntime.execution.claim.WorkerExecutionClaimRepository;
import com.mtx.dataplatform.workerruntime.execution.executor.WorkerExecutorRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DelegatingDataSource;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.TransactionSystemException;
import org.springframework.transaction.support.TransactionTemplate;

import javax.sql.DataSource;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

/**
 * 先完成真实的 JDBC 提交，再让提交调用失败。这与"在数据库事务结束前就抛异常的
 * 仓储 mock"是两种不同的情形。
 */
@ActiveProfiles("test")
@SpringBootTest(properties = {
        "spring.kafka.listener.auto-startup=false",
        "worker-runtime.outbox.publisher.enabled=false"
})
class ClaimCommitUncertaintyIntegrationTest implements DisableWorkerRunner {
    @Autowired private JdbcTemplate jdbc;

    private final List<String> taskIds = new ArrayList<>();

    @AfterEach
    void cleanFixtures() {
        for (String taskId : taskIds) {
            jdbc.update("DELETE FROM worker_execution_work_item WHERE task_id = ?", taskId);
            jdbc.update("DELETE FROM worker_execution_registration WHERE task_id = ?", taskId);
        }
    }

    @Test
    void committedClaimThatThrowsToTheCallerKeepsTheBudgetAndTheRow() throws Exception {
        String suffix = UUID.randomUUID().toString().replace("-", "");
        String taskId = "claim-commit-uncertain-" + suffix;
        String attemptId = "attempt-" + suffix;
        taskIds.add(taskId);
        insertReady(taskId, attemptId);
        DataSource dataSource = jdbc.getDataSource();
        assertThat(dataSource).isNotNull();
        try (Connection raw = dataSource.getConnection()) {
            try {
                SingleConnectionDataSource single = new SingleConnectionDataSource(raw, true);
                DataSource failing = new CommitThenThrowDataSource(single);
                WorkerExecutionClaimRepository failingClaims = new WorkerExecutionClaimRepository(
                        new JdbcTemplate(failing),
                        new TransactionTemplate(new DataSourceTransactionManager(failing)));
                WorkerExecutionRunner runner = new WorkerExecutionRunner(
                        failingClaims,
                        mock(ExecutionRegistrationSnapshotLoader.class),
                        mock(WorkerExecutorRegistry.class),
                        mock(IngestionRawPayloadResolver.class),
                        mock(com.mtx.dataplatform.workerruntime.execution.ods.OdsRowInputResolver.class),
                        mock(com.mtx.dataplatform.workerruntime.execution.dws.DwsWindowInputResolver.class),
                        mock(com.mtx.dataplatform.workerruntime.execution.transform.DataTransformInputResolver.class),
                        mock(ClaimAwareExecutionResultService.class));
                RunnerClaimBudget budget = new RunnerClaimBudget(1);

                assertThatThrownBy(() -> runner.runOne(
                        "runner-uncertain", Duration.ofSeconds(30), Duration.ofSeconds(10),
                        taskId, attemptId, budget))
                        .isInstanceOf(TransactionSystemException.class)
                        .hasRootCauseMessage("commit completed then transport failed");
                assertThat(budget.isExhausted()).isTrue();
                assertThat(runner.runOne(
                        "runner-uncertain", Duration.ofSeconds(30), Duration.ofSeconds(10),
                        taskId, attemptId, budget)).isNull();
                assertThat(status(taskId, attemptId)).isEqualTo("CLAIMED");
                assertThat(generation(taskId, attemptId)).isEqualTo(1L);
            } finally {
                raw.setAutoCommit(true);
            }
        }
    }

    private void insertReady(String taskId, String attemptId) {
        String eventId = UUID.randomUUID().toString();
        jdbc.update("""
                INSERT INTO worker_execution_registration
                    (task_id, attempt_id, event_id, fencing_token, pipeline_id, pipeline_version,
                     execution_context, registration_status, registered_at)
                VALUES (?, ?, ?, 7, 'claim-test-pipeline', 'v1',
                        JSON_OBJECT(), 'REGISTERED', UTC_TIMESTAMP(6))
                """, taskId, attemptId, eventId);
        Long registrationId = jdbc.queryForObject("""
                SELECT registration_id FROM worker_execution_registration
                WHERE task_id = ? AND attempt_id = ?
                """, Long.class, taskId, attemptId);
        jdbc.update("""
                INSERT INTO worker_execution_work_item
                    (task_id, attempt_id, registration_id, work_status, available_at,
                     claim_generation, created_at, updated_at)
                VALUES (?, ?, ?, 'READY', TIMESTAMP('2000-01-01 00:00:00'), 0, UTC_TIMESTAMP(6), UTC_TIMESTAMP(6))
                """, taskId, attemptId, registrationId);
    }

    private String status(String taskId, String attemptId) {
        return jdbc.queryForObject("""
                SELECT work_status FROM worker_execution_work_item
                WHERE task_id = ? AND attempt_id = ?
                """, String.class, taskId, attemptId);
    }

    private long generation(String taskId, String attemptId) {
        return jdbc.queryForObject("""
                SELECT claim_generation FROM worker_execution_work_item
                WHERE task_id = ? AND attempt_id = ?
                """, Long.class, taskId, attemptId);
    }

    /**
     * 先完成数据库提交，再让 Spring 视为提交结果的那次 JDBC 调用失败。
     * 当调用方看到错误时，claim 行必须已经是持久化的。
     */
    private static final class CommitThenThrowDataSource extends DelegatingDataSource {
        private CommitThenThrowDataSource(DataSource target) {
            super(target);
        }

        @Override
        public Connection getConnection() throws SQLException {
            return commitThenThrow(obtainTargetDataSource().getConnection());
        }

        @Override
        public Connection getConnection(String username, String password) throws SQLException {
            return commitThenThrow(obtainTargetDataSource().getConnection(username, password));
        }

        private static Connection commitThenThrow(Connection delegate) {
            return (Connection) Proxy.newProxyInstance(
                    Connection.class.getClassLoader(),
                    new Class<?>[] {Connection.class},
                    (proxy, method, args) -> {
                        if ("commit".equals(method.getName()) && (args == null || args.length == 0)) {
                            delegate.commit();
                            throw new SQLException("commit completed then transport failed");
                        }
                        try {
                            return method.invoke(delegate, args);
                        } catch (InvocationTargetException exception) {
                            Throwable cause = exception.getCause();
                            if (cause instanceof RuntimeException runtime) {
                                throw runtime;
                            }
                            if (cause instanceof Error error) {
                                throw error;
                            }
                            if (cause instanceof SQLException sql) {
                                throw sql;
                            }
                            throw exception;
                        }
                    });
        }
    }
}
