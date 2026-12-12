package com.mtx.dataplatform.dataservice.queryexecution;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** 验证单调时钟预算的耗尽判断和剩余时间精度。 */
class QueryExecutionDeadlineTest {

    @Test
    void shouldCalculateRemainingBudgetUsingMonotonicElapsedTime() {
        AtomicLong clock = new AtomicLong(10_000_000L);
        QueryExecutionDeadline deadline = QueryExecutionDeadline.start(Duration.ofSeconds(2), clock::get);

        assertThat(deadline.remainingNanos()).isEqualTo(2_000_000_000L);
        clock.addAndGet(500_000_000L);
        assertThat(deadline.remainingMillis()).isEqualTo(1_500L);
        assertThat(deadline.isExpired()).isFalse();
    }

    @Test
    void shouldRoundRemainingMillisecondsDown() {
        AtomicLong clock = new AtomicLong(0);
        QueryExecutionDeadline deadline = QueryExecutionDeadline.start(Duration.ofMillis(5), clock::get);

        clock.set(4_500_000L);
        assertThat(deadline.remainingNanos()).isEqualTo(500_000L);
        assertThat(deadline.remainingMillis()).isZero();
        assertThat(deadline.isExpired()).isFalse();
    }

    @Test
    void shouldReportExpiredBudgetAsZero() {
        AtomicLong clock = new AtomicLong(100);
        QueryExecutionDeadline deadline = QueryExecutionDeadline.start(Duration.ofMillis(10), clock::get);

        clock.addAndGet(10_000_000L);
        assertThat(deadline.remainingNanos()).isZero();
        assertThat(deadline.remainingMillis()).isZero();
        assertThat(deadline.isExpired()).isTrue();
    }

    @Test
    void shouldRejectNonPositiveBudget() {
        assertThatThrownBy(() -> QueryExecutionDeadline.start(Duration.ZERO, () -> 0L))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> QueryExecutionDeadline.start(Duration.ofNanos(-1), () -> 0L))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
