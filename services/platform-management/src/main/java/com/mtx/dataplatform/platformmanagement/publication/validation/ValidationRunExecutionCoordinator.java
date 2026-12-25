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
 * 围绕规则执行来协调持久化的 Validation Run 生命周期。
 *
 * <p>启动 Run 与提交其结果始终是两个独立的短事务。规则求值在数据库事务之外运行。
 * 心跳负责维持执行租约，生命周期服务与完成服务则对过期的执行令牌实施栅栏隔离（fencing）。</p>
 *
 * <p>心跳执行器由应用自己管理，因此它的容量与关闭生命周期是显式的，
 * 而不是隐藏在某个静态单线程执行器里。</p>
 *
 * <p>规则实现抛出失败时，刻意不将其翻译成 FAILED 或 PASSED。Run 保持 RUNNING，
 * 由租约回收保守地最终判定为 INDETERMINATE。</p>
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
