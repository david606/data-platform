package com.mtx.dataplatform.platformmanagement.publication.validation;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class ValidationRunExecutionCoordinatorTest {

    private ValidationRunLifecycleService lifecycle;
    private ValidationRuleExecutionService ruleExecution;
    private ValidationRunCompletionService completion;
    private ValidationRunExecutionCoordinator coordinator;

    @BeforeEach
    void setUp() {
        lifecycle = mock(ValidationRunLifecycleService.class);
        ruleExecution = mock(ValidationRuleExecutionService.class);
        completion = mock(ValidationRunCompletionService.class);
        coordinator = new ValidationRunExecutionCoordinator(lifecycle, ruleExecution, completion);
    }

    @Test
    void shouldStartExecuteAndCompleteUsingTheIssuedExecutionToken() {
        var command = new ValidationRunExecutionCoordinator.ExecuteValidationRunCommand(
                "intent-1", "quality", "v1", Duration.ofMinutes(2), "test", "correlation-1");
        var started = new ValidationRunLifecycleService.ValidationRunStarted(
                "run-1", "intent-1", "manifest-1", "quality", "v1", "token-1",
                LocalDateTime.now());
        var outcomes = List.of(new ValidationRunCompletionService.RuleOutcome(
                "schema", "1", "PASSED", null, null, 10L, 0L));
        var completed = new ValidationRunCompletionService.ValidationRunCompleted(
                "run-1", "intent-1", "PASSED", "READY_TO_PUBLISH", 1, 1, 0, 0);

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
    void shouldNotCompleteWhenRuleExecutionFails() {
        var command = new ValidationRunExecutionCoordinator.ExecuteValidationRunCommand(
                "intent-1", "quality", "v1", Duration.ofMinutes(2), "test", "correlation-1");
        var started = new ValidationRunLifecycleService.ValidationRunStarted(
                "run-1", "intent-1", "manifest-1", "quality", "v1", "token-1",
                LocalDateTime.now());
        when(lifecycle.start(org.mockito.ArgumentMatchers.any())).thenReturn(started);
        when(ruleExecution.execute("run-1", "token-1"))
                .thenThrow(new IllegalStateException("rule dependency unavailable"));

        assertThatThrownBy(() -> coordinator.execute(command))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("rule dependency unavailable");

        org.mockito.Mockito.verify(completion, never()).complete(org.mockito.ArgumentMatchers.any());
    }

    @Test
    void shouldRejectInvalidLeaseBeforeStartingARun() {
        var command = new ValidationRunExecutionCoordinator.ExecuteValidationRunCommand(
                "intent-1", "quality", "v1", Duration.ZERO, "test", "correlation-1");

        assertThatThrownBy(() -> coordinator.execute(command))
                .isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(lifecycle, ruleExecution, completion);
    }
}
