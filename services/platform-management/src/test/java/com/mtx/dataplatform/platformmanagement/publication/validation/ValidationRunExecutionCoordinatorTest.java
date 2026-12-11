package com.mtx.dataplatform.platformmanagement.publication.validation;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class ValidationRunExecutionCoordinatorTest {

    private ValidationRunLifecycleService lifecycle;
    private ValidationRuleExecutionService ruleExecution;
    private ValidationRunCompletionService completion;
    private ValidationRunExecutionCoordinator coordinator;
    private ScheduledExecutorService heartbeatExecutor;

    @BeforeEach
    void setUp() {
        lifecycle = mock(ValidationRunLifecycleService.class);
        ruleExecution = mock(ValidationRuleExecutionService.class);
        completion = mock(ValidationRunCompletionService.class);
        heartbeatExecutor = Executors.newScheduledThreadPool(2);
        coordinator = new ValidationRunExecutionCoordinator(lifecycle, ruleExecution, completion, heartbeatExecutor);
    }

    @org.junit.jupiter.api.AfterEach
    void tearDown() { heartbeatExecutor.shutdownNow(); }

    @Test
    void shouldStartExecuteAndCompleteUsingTheIssuedExecutionToken() {
        var command = command(Duration.ofMinutes(2));
        var started = started();
        var outcomes = outcomes();
        var completed = completed();

        when(lifecycle.start(org.mockito.ArgumentMatchers.any())).thenReturn(started);
        when(ruleExecution.execute("run-1", "token-1")).thenReturn(outcomes);
        when(completion.complete(org.mockito.ArgumentMatchers.any())).thenReturn(completed);

        var result = coordinator.execute(command);

        assertThat(result.started()).isSameAs(started);
        assertThat(result.completed()).isSameAs(completed);
        var order = inOrder(lifecycle, ruleExecution, completion);
        order.verify(lifecycle).start(org.mockito.ArgumentMatchers.any());
        order.verify(ruleExecution).execute("run-1", "token-1");
        order.verify(completion).complete(org.mockito.ArgumentMatchers.argThat(c ->
                c.validationRunId().equals("run-1")
                        && c.executionToken().equals("token-1")
                        && c.ruleOutcomes().equals(outcomes)
                        && c.actorId().equals("test")
                        && c.correlationId().equals("correlation-1")));
    }

    @Test
    void shouldRenewLeaseWhileRuleEvaluationIsRunning() {
        when(lifecycle.start(org.mockito.ArgumentMatchers.any())).thenReturn(started());
        when(ruleExecution.execute("run-1", "token-1")).thenAnswer(invocation -> {
            Thread.sleep(100);
            return outcomes();
        });
        when(completion.complete(org.mockito.ArgumentMatchers.any())).thenReturn(completed());

        coordinator.execute(command(Duration.ofMillis(30)));

        verify(lifecycle, timeout(100).atLeastOnce()).renewLease(org.mockito.ArgumentMatchers.argThat(
                c -> c.validationRunId().equals("run-1")
                        && c.executionToken().equals("token-1")
                        && c.leaseDuration().equals(Duration.ofMillis(30))));
        verify(completion).complete(org.mockito.ArgumentMatchers.any());
    }

    @Test
    void shouldRenewTwoConcurrentRunsWithoutSerializingHeartbeats() throws Exception {
        AtomicInteger sequence = new AtomicInteger();
        when(lifecycle.start(org.mockito.ArgumentMatchers.any())).thenAnswer(invocation -> {
            int n = sequence.incrementAndGet();
            return new ValidationRunLifecycleService.ValidationRunStarted(
                    "run-" + n, "intent-" + n, "manifest-" + n, "quality", "v1",
                    "token-" + n, LocalDateTime.now());
        });
        CountDownLatch bothRulesStarted = new CountDownLatch(2);
        when(ruleExecution.execute(org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString()))
                .thenAnswer(invocation -> {
                    bothRulesStarted.countDown();
                    if (!bothRulesStarted.await(2, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("Concurrent rule executions did not overlap");
                    }
                    Thread.sleep(120);
                    return outcomes();
                });
        when(completion.complete(org.mockito.ArgumentMatchers.any())).thenReturn(completed());

        var callers = Executors.newFixedThreadPool(2);
        try {
            var first = callers.submit(() -> coordinator.execute(command(Duration.ofMillis(30))));
            var second = callers.submit(() -> coordinator.execute(command(Duration.ofMillis(30))));
            first.get(3, TimeUnit.SECONDS);
            second.get(3, TimeUnit.SECONDS);
        } finally {
            callers.shutdownNow();
        }

        verify(lifecycle, timeout(100).atLeastOnce()).renewLease(
                org.mockito.ArgumentMatchers.argThat(c -> c.validationRunId().equals("run-1")));
        verify(lifecycle, timeout(100).atLeastOnce()).renewLease(
                org.mockito.ArgumentMatchers.argThat(c -> c.validationRunId().equals("run-2")));
        verify(completion, org.mockito.Mockito.times(2)).complete(org.mockito.ArgumentMatchers.any());
    }

    @Test
    void shouldNotCompleteWhenRuleExecutionFails() {
        when(lifecycle.start(org.mockito.ArgumentMatchers.any())).thenReturn(started());
        when(ruleExecution.execute("run-1", "token-1"))
                .thenThrow(new IllegalStateException("rule dependency unavailable"));

        assertThatThrownBy(() -> coordinator.execute(command(Duration.ofMinutes(2))))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("rule dependency unavailable");

        org.mockito.Mockito.verify(completion, never()).complete(org.mockito.ArgumentMatchers.any());
    }

    @Test
    void shouldNotCompleteWhenLeaseRenewalFails() {
        when(lifecycle.start(org.mockito.ArgumentMatchers.any())).thenReturn(started());
        when(lifecycle.renewLease(org.mockito.ArgumentMatchers.any()))
                .thenThrow(new ValidationRunCompletionService.ValidationExecutionFencedException("run-1"));
        when(ruleExecution.execute("run-1", "token-1")).thenAnswer(invocation -> {
            Thread.sleep(80);
            return outcomes();
        });

        assertThatThrownBy(() -> coordinator.execute(command(Duration.ofMillis(30))))
                .isInstanceOf(ValidationRunExecutionCoordinator.ValidationLeaseRenewalFailedException.class);
        verify(completion, never()).complete(org.mockito.ArgumentMatchers.any());
    }

    @Test
    void shouldRejectInvalidLeaseBeforeStartingARun() {
        assertThatThrownBy(() -> coordinator.execute(command(Duration.ofMillis(2))))
                .isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(lifecycle, ruleExecution, completion);
    }

    private static ValidationRunExecutionCoordinator.ExecuteValidationRunCommand command(Duration lease) {
        return new ValidationRunExecutionCoordinator.ExecuteValidationRunCommand(
                "intent-1", "quality", "v1", lease, "test", "correlation-1");
    }

    private static ValidationRunLifecycleService.ValidationRunStarted started() {
        return new ValidationRunLifecycleService.ValidationRunStarted(
                "run-1", "intent-1", "manifest-1", "quality", "v1", "token-1", LocalDateTime.now());
    }

    private static List<ValidationRunCompletionService.RuleOutcome> outcomes() {
        return List.of(new ValidationRunCompletionService.RuleOutcome(
                "schema", "1", "PASSED", null, null, 10L, 0L));
    }

    private static ValidationRunCompletionService.ValidationRunCompleted completed() {
        return new ValidationRunCompletionService.ValidationRunCompleted(
                "run-1", "intent-1", "PASSED", "READY_TO_PUBLISH", 1, 1, 0, 0);
    }
}
