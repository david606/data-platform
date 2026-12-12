package com.mtx.dataplatform.dataservice.queryregistry;

import com.mtx.dataplatform.dataservice.queryexecution.QueryExecutionDeadline;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.PreparedStatementCreator;
import org.springframework.jdbc.core.ResultSetExtractor;
import org.springframework.transaction.PlatformTransactionManager;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.SQLTimeoutException;
import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class QueryDefinitionRegistryRepositoryJdbcDeadlineTest {

    @Test
    void shouldSetStatementTimeoutFromRemainingBudgetAfterStatementCreation() throws Exception {
        JdbcTemplate jdbcTemplate = mock(JdbcTemplate.class);
        Connection connection = mock(Connection.class);
        PreparedStatement statement = mock(PreparedStatement.class);
        when(connection.prepareStatement(anyString())).thenReturn(statement);
        when(jdbcTemplate.query(any(PreparedStatementCreator.class), any(ResultSetExtractor.class)))
                .thenAnswer(invocation -> {
                    // 通过执行真实的 PreparedStatementCreator 路径，验证 Statement 创建后的超时设置。
                    PreparedStatementCreator creator = invocation.getArgument(0);
                    creator.createPreparedStatement(connection);
                    return null;
                });

        QueryDefinitionRegistryRepository repository = repository(jdbcTemplate);
        QueryExecutionDeadline deadline = QueryExecutionDeadline.start(Duration.ofMillis(2900));

        Optional<QueryDefinitionRegistryRepository.StoredQueryDefinition> result =
                repository.findExact("dataset", "query", "v1", deadline);

        assertThat(result).isEmpty();
        verify(statement).setQueryTimeout(2);
        verify(statement).setString(1, "dataset");
        verify(statement).setString(2, "query");
        verify(statement).setString(3, "v1");
    }

    @Test
    void shouldPreserveConnectionPoolAcquisitionFailureWhileBudgetRemains() {
        JdbcTemplate jdbcTemplate = mock(JdbcTemplate.class);
        DataAccessResourceFailureException poolFailure =
                new DataAccessResourceFailureException("连接池暂时无法提供连接");
        when(jdbcTemplate.query(any(PreparedStatementCreator.class), any(ResultSetExtractor.class)))
                .thenThrow(poolFailure);

        QueryDefinitionRegistryRepository repository = repository(jdbcTemplate);
        QueryExecutionDeadline deadline = QueryExecutionDeadline.start(Duration.ofSeconds(10));

        assertThatThrownBy(() -> repository.findExact("dataset", "query", "v1", deadline))
                .isSameAs(poolFailure);
    }

    @Test
    void shouldClassifyJdbcStatementTimeoutAsQueryDefinitionLookupTimeout() {
        JdbcTemplate jdbcTemplate = mock(JdbcTemplate.class);
        when(jdbcTemplate.query(any(PreparedStatementCreator.class), any(ResultSetExtractor.class)))
                .thenThrow(new DataAccessResourceFailureException(
                        "JDBC 查询超时", new SQLTimeoutException("statement timeout")));

        QueryDefinitionRegistryRepository repository = repository(jdbcTemplate);
        QueryExecutionDeadline deadline = QueryExecutionDeadline.start(Duration.ofSeconds(10));

        assertThatThrownBy(() -> repository.findExact("dataset", "query", "v1", deadline))
                .isInstanceOf(QueryDefinitionRegistryRepository.QueryDefinitionLookupTimeoutException.class);
    }

    @Test
    void shouldClassifyDataAccessFailureAsTimeoutWhenDeadlineExpiresDuringPoolAcquisition() {
        JdbcTemplate jdbcTemplate = mock(JdbcTemplate.class);
        AtomicLong clock = new AtomicLong();
        QueryExecutionDeadline deadline =
                QueryExecutionDeadline.start(Duration.ofSeconds(10), clock::get);
        when(jdbcTemplate.query(any(PreparedStatementCreator.class), any(ResultSetExtractor.class)))
                .thenAnswer(invocation -> {
                    // 模拟连接池等待期间预算耗尽后返回资源获取失败。
                    clock.set(Duration.ofSeconds(10).toNanos());
                    throw new DataAccessResourceFailureException("连接获取返回时预算已耗尽");
                });

        QueryDefinitionRegistryRepository repository = repository(jdbcTemplate);

        assertThatThrownBy(() -> repository.findExact("dataset", "query", "v1", deadline))
                .isInstanceOf(QueryDefinitionRegistryRepository.QueryDefinitionLookupTimeoutException.class);
    }

    @Test
    void shouldCloseStatementAndRetainCloseFailureWhenTimeoutConfigurationFails() throws Exception {
        JdbcTemplate jdbcTemplate = mock(JdbcTemplate.class);
        Connection connection = mock(Connection.class);
        PreparedStatement statement = mock(PreparedStatement.class);
        SQLException setupFailure = new SQLException("设置 Statement 超时失败");
        SQLException closeFailure = new SQLException("关闭 Statement 失败");
        when(connection.prepareStatement(anyString())).thenReturn(statement);
        org.mockito.Mockito.doAnswer(invocation -> {
            throw setupFailure;
        }).when(statement).setQueryTimeout(anyInt());
        org.mockito.Mockito.doThrow(closeFailure).when(statement).close();
        when(jdbcTemplate.query(any(PreparedStatementCreator.class), any(ResultSetExtractor.class)))
                .thenAnswer(invocation -> {
                    PreparedStatementCreator creator = invocation.getArgument(0);
                    try {
                        creator.createPreparedStatement(connection);
                        return null;
                    } catch (SQLException exception) {
                        throw new DataAccessResourceFailureException("Statement 初始化失败", exception);
                    }
                });

        QueryDefinitionRegistryRepository repository = repository(jdbcTemplate);
        QueryExecutionDeadline deadline = QueryExecutionDeadline.start(Duration.ofSeconds(10));

        assertThatThrownBy(() -> repository.findExact("dataset", "query", "v1", deadline))
                .isInstanceOf(DataAccessResourceFailureException.class)
                .satisfies(failure -> {
                    Throwable cause = failure.getCause();
                    assertThat(cause).isSameAs(setupFailure);
                    assertThat(cause.getSuppressed()).containsExactly(closeFailure);
                });
    }

    private static QueryDefinitionRegistryRepository repository(JdbcTemplate jdbcTemplate) {
        return new QueryDefinitionRegistryRepository(jdbcTemplate, mock(PlatformTransactionManager.class));
    }
}
