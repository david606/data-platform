package com.mtx.dataplatform.platformmanagement.publication.validation;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Coordinates the persisted Validation Run lifecycle around rule execution.
 *
 * <p>Starting the Run and committing its outcome remain separate short transactions.
 * Rule evaluation runs outside a database transaction. A heartbeat keeps the execution
 * lease alive, while the lifecycle and completion services fence stale execution tokens.</p>
 *
 * <p>The heartbeat executor is application-managed so its capacity and shutdown lifecycle
 * are explicit rather than hidden in a static single-thread executor.</p>
 *
 * <p>Rule implementation failures are deliberately not translated into FAILED or PASSED.
 * The Run remains RUNNING and is conservatively finalized as INDETERMINATE by lease recovery.</p>
 */
@Service
public class ValidationRunExecutionCoordinator {

    private final ValidationRunLifecycleService lifecycle;
    private final ValidationRuleExecutionService ruleExecution;
    private final ValidationRunCompletionService completion;
    private final ScheduledExecutorService heartbeatExecutor;

    public ValidationRunExecutionCoordinator(
            ValidationRunLifecycleService lifecycle,
            ValidationRuleExecutionService ruleExecution,
            ValidationRunCompletionService completion,
            @Qualifier("validationHeartbeatExecutor") ScheduledExecutorService heartbeatExecutor
    ) {
        this.lifecycle = lifecycle;
        this.ruleExecution = ruleExecution;
        this.completion = completion;
        this.heartbeatExecutor = heartbeatExecutor;
    }

    public ValidationRunExecutionCompleted execute(ExecuteValidationRunCommand command) {
        validate(command);
        ValidationRunLifecycleService.ValidationRunStarted started = lifecycle.start(
                new ValidationRunLifecycleService.StartValidationRunCommand(
                        command.writeIntentId(), command.ruleSetId(), command.ruleSetVersion(),
                        command.leaseDuration(), command.actorId(), command.correlationId()
                )
        );

        AtomicReference<RuntimeException> heartbeatFailure = new AtomicReference<>();
        Object heartbeatLock = new Object();
        boolean[] heartbeatStopped = {false};
        long intervalMillis = Math.max(1L, command.leaseDuration().toMillis() / 3L);
        Runnable heartbeat = () -> {
            synchronized (heartbeatLock) {
                if (heartbeatStopped[0] || heartbeatFailure.get() != null) return;
                try {
                    lifecycle.renewLease(new ValidationRunLifecycleService.RenewValidationRunLeaseCommand(
                            started.validationRunId(), started.executionToken(), command.leaseDuration()
                    ));
                } catch (RuntimeException failure) {
                    heartbeatFailure.compareAndSet(null, failure);
                }
            }
        };
        ScheduledFuture<?> heartbeatFuture = heartbeatExecutor.scheduleWithFixedDelay(
                heartbeat, intervalMillis, intervalMillis, TimeUnit.MILLISECONDS
        );

        List<ValidationRunCompletionService.RuleOutcome> outcomes;
        try {
            outcomes = ruleExecution.execute(started.validationRunId(), started.executionToken());
        } finally {
            // 等待正在执行的续租完成，再停止心跳，避免完成事务与续租事务交错。
            synchronized (heartbeatLock) {
                heartbeatStopped[0] = true;
                heartbeatFuture.cancel(false);
            }
        }

        RuntimeException renewalFailure = heartbeatFailure.get();
        if (renewalFailure != null) {
            throw new ValidationLeaseRenewalFailedException(started.validationRunId(), renewalFailure);
        }

        ValidationRunCompletionService.ValidationRunCompleted completed = completion.complete(
                new ValidationRunCompletionService.CompleteValidationRunCommand(
                        started.validationRunId(), started.executionToken(), outcomes,
                        command.actorId(), command.correlationId()
                )
        );
        return new ValidationRunExecutionCompleted(started, completed);
    }

    private static void validate(ExecuteValidationRunCommand command) {
        Objects.requireNonNull(command, "command");
        requireText(command.writeIntentId(), "writeIntentId");
        requireText(command.ruleSetId(), "ruleSetId");
        requireText(command.ruleSetVersion(), "ruleSetVersion");
        requireText(command.actorId(), "actorId");
        requireText(command.correlationId(), "correlationId");
        Objects.requireNonNull(command.leaseDuration(), "leaseDuration");
        if (command.leaseDuration().isNegative()
                || command.leaseDuration().compareTo(Duration.ofMillis(3)) < 0) {
            throw new IllegalArgumentException("leaseDuration must be at least three milliseconds");
        }
    }

    private static void requireText(String value, String name) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException(name + " must not be blank");
    }

    public record ExecuteValidationRunCommand(
            String writeIntentId, String ruleSetId, String ruleSetVersion,
            Duration leaseDuration, String actorId, String correlationId
    ) { }

    public record ValidationRunExecutionCompleted(
            ValidationRunLifecycleService.ValidationRunStarted started,
            ValidationRunCompletionService.ValidationRunCompleted completed
    ) {
        public ValidationRunExecutionCompleted {
            Objects.requireNonNull(started, "started");
            Objects.requireNonNull(completed, "completed");
        }
    }

    public static class ValidationLeaseRenewalFailedException extends RuntimeException {
        public ValidationLeaseRenewalFailedException(String runId, Throwable cause) {
            super("Validation Run lease renewal failed; completion is fenced for Run: " + runId, cause);
        }
    }
}
