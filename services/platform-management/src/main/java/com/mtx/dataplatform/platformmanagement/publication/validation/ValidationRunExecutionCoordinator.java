package com.mtx.dataplatform.platformmanagement.publication.validation;

import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.List;
import java.util.Objects;

/**
 * Coordinates the persisted Validation Run lifecycle around rule execution.
 *
 * <p>Starting the Run and committing its outcome remain separate short transactions.
 * Rule evaluation runs between them, outside a database transaction. Completion re-checks
 * the execution token and lease, so an expired or recovered Run cannot publish stale results.</p>
 *
 * <p>Rule implementation failures are deliberately not translated into FAILED or PASSED.
 * The Run remains RUNNING and is conservatively finalized as INDETERMINATE by lease recovery.</p>
 */
@Service
public class ValidationRunExecutionCoordinator {

    private final ValidationRunLifecycleService lifecycle;
    private final ValidationRuleExecutionService ruleExecution;
    private final ValidationRunCompletionService completion;

    public ValidationRunExecutionCoordinator(
            ValidationRunLifecycleService lifecycle,
            ValidationRuleExecutionService ruleExecution,
            ValidationRunCompletionService completion
    ) {
        this.lifecycle = lifecycle;
        this.ruleExecution = ruleExecution;
        this.completion = completion;
    }

    /**
     * Starts a fixed Rule Set snapshot, evaluates it, then submits the exact outcomes
     * under the execution token issued for that Run.
     *
     * <p>The caller chooses the initial lease duration. This synchronous first version
     * does not invent a renewal cadence; if evaluation outlives the lease, completion is
     * fenced and the existing expiry-recovery path returns the Intent to OUTPUT_REGISTERED.</p>
     */
    public ValidationRunExecutionCompleted execute(ExecuteValidationRunCommand command) {
        validate(command);

        ValidationRunLifecycleService.ValidationRunStarted started = lifecycle.start(
                new ValidationRunLifecycleService.StartValidationRunCommand(
                        command.writeIntentId(),
                        command.ruleSetId(),
                        command.ruleSetVersion(),
                        command.leaseDuration(),
                        command.actorId(),
                        command.correlationId()
                )
        );

        List<ValidationRunCompletionService.RuleOutcome> outcomes =
                ruleExecution.execute(started.validationRunId(), started.executionToken());

        ValidationRunCompletionService.ValidationRunCompleted completed = completion.complete(
                new ValidationRunCompletionService.CompleteValidationRunCommand(
                        started.validationRunId(),
                        started.executionToken(),
                        outcomes,
                        command.actorId(),
                        command.correlationId()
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
                || command.leaseDuration().isZero()
                || command.leaseDuration().toNanos() < 1_000L) {
            throw new IllegalArgumentException("leaseDuration must be at least one microsecond");
        }
    }

    private static void requireText(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
    }

    public record ExecuteValidationRunCommand(
            String writeIntentId,
            String ruleSetId,
            String ruleSetVersion,
            Duration leaseDuration,
            String actorId,
            String correlationId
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
}
