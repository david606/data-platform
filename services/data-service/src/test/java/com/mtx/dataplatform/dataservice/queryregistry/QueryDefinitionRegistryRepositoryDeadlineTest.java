package com.mtx.dataplatform.dataservice.queryregistry;

import com.mtx.dataplatform.dataservice.queryexecution.QueryExecutionDeadline;
import org.junit.jupiter.api.Test;

import java.sql.SQLException;
import java.sql.SQLTimeoutException;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class QueryDefinitionRegistryRepositoryDeadlineTest {

    @Test
    void shouldRoundJdbcTimeoutDownWithoutExpandingTheRemainingBudget() {
        AtomicLong clock = new AtomicLong();
        QueryExecutionDeadline deadline = QueryExecutionDeadline.start(Duration.ofMillis(1900), clock::get);

        assertThat(QueryDefinitionRegistryRepository.queryTimeoutSeconds(deadline)).isEqualTo(1);
    }

    @Test
    void shouldRejectBudgetBelowJdbcSecondGranularityBeforeOpeningAConnection() {
        AtomicLong clock = new AtomicLong();
        QueryExecutionDeadline deadline = QueryExecutionDeadline.start(Duration.ofMillis(999), clock::get);

        assertThatThrownBy(() -> QueryDefinitionRegistryRepository.queryTimeoutSeconds(deadline))
                .isInstanceOf(QueryDefinitionRegistryRepository.QueryDefinitionLookupTimeoutException.class);
    }

    @Test
    void shouldRejectAnAlreadyExpiredBudget() {
        AtomicLong clock = new AtomicLong();
        QueryExecutionDeadline deadline = QueryExecutionDeadline.start(Duration.ofSeconds(1), clock::get);
        clock.set(Duration.ofSeconds(1).toNanos());

        assertThatThrownBy(() -> QueryDefinitionRegistryRepository.queryTimeoutSeconds(deadline))
                .isInstanceOf(QueryDefinitionRegistryRepository.QueryDefinitionLookupTimeoutException.class);
    }

    @Test
    void shouldRecognizeSqlTimeoutWithoutClassifyingOrdinarySqlFailures() {
        assertThat(QueryDefinitionRegistryRepository.isTimeoutException(
                new RuntimeException("wrapped", new SQLTimeoutException("query timeout")))).isTrue();
        assertThat(QueryDefinitionRegistryRepository.isTimeoutException(
                new SQLException("connection refused"))).isFalse();
    }
}
