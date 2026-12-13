package com.mtx.dataplatform.dataservice.queryexecution;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class QueryCancellationContextTest {

    @Test
    void shouldStartWithoutCancellationRequest() {
        QueryCancellationContext context = new QueryCancellationContext();
        assertThat(context.isCancellationRequested()).isFalse();
        assertThat(context.reason()).isNull();
    }

    @Test
    void shouldKeepTheFirstCancellationReason() {
        QueryCancellationContext context = new QueryCancellationContext();
        assertThat(context.cancel(QueryCancellationReason.CLIENT_DISCONNECTED)).isTrue();
        assertThat(context.cancel(QueryCancellationReason.EXECUTION_TIMEOUT)).isFalse();
        assertThat(context.cancel(QueryCancellationReason.CALLER_CANCELLED)).isFalse();
        assertThat(context.reason()).isEqualTo(QueryCancellationReason.CLIENT_DISCONNECTED);
    }

    @Test
    void shouldRejectNullCancellationReason() {
        QueryCancellationContext context = new QueryCancellationContext();
        assertThatThrownBy(() -> context.cancel(null)).isInstanceOf(NullPointerException.class);
        assertThat(context.isCancellationRequested()).isFalse();
    }

    @Test
    void shouldAllowOnlyOneReasonToWinConcurrentCancellationRace() throws Exception {
        QueryCancellationContext context = new QueryCancellationContext();
        List<QueryCancellationReason> reasons = List.of(QueryCancellationReason.values());
        CountDownLatch ready = new CountDownLatch(reasons.size());
        CountDownLatch start = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(reasons.size())) {
            List<Future<Boolean>> results = new ArrayList<>();
            for (QueryCancellationReason reason : reasons) {
                results.add(executor.submit(() -> {
                    ready.countDown();
                    start.await();
                    return context.cancel(reason);
                }));
            }
            ready.await();
            start.countDown();
            long winners = 0;
            for (Future<Boolean> result : results) if (result.get()) winners++;
            assertThat(winners).isEqualTo(1);
            assertThat(context.reason()).isIn(reasons);
        }
    }
}
