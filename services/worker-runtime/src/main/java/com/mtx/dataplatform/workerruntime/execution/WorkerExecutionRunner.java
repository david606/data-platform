package com.mtx.dataplatform.workerruntime.execution;

import com.mtx.dataplatform.workerruntime.execution.claim.WorkerExecutionClaimRepository;
import com.mtx.dataplatform.workerruntime.execution.claim.WorkerExecutionClaimRepository.Claim;
import com.mtx.dataplatform.workerruntime.execution.executor.WorkerExecutionResult;
import com.mtx.dataplatform.workerruntime.execution.executor.WorkerExecutor;
import com.mtx.dataplatform.workerruntime.execution.executor.WorkerExecutorRegistry;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Coordinates one durable Work Item execution.
 *
 * The Runner owns the short Claim transitions and result handoff, but never holds a
 * database transaction while an Executor runs. Executors receive only an immutable
 * Registration snapshot; output persistence and the final fenced commit remain behind
 * their existing dedicated services.
 */
@Service
public class WorkerExecutionRunner {

    private final WorkerExecutionClaimRepository claims;
    private final ExecutionRegistrationSnapshotLoader snapshots;
    private final WorkerExecutorRegistry executors;
    private final ClaimAwareExecutionResultService results;

    public WorkerExecutionRunner(
            WorkerExecutionClaimRepository claims,
            ExecutionRegistrationSnapshotLoader snapshots,
            WorkerExecutorRegistry executors,
            ClaimAwareExecutionResultService results) {
        this.claims = claims;
        this.snapshots = snapshots;
        this.executors = executors;
        this.results = results;
    }

    /**
     * Claims and executes at most one Work Item. A null result means the queue had no
     * currently eligible item. Lease and heartbeat durations are supplied by the
     * caller; this class intentionally does not establish production policy defaults.
     */
    public RunResult runOne(
            String runnerId,
            Duration leaseDuration,
            Duration heartbeatInterval) {
        return runOne(runnerId, leaseDuration, heartbeatInterval, null, null, null);
    }

    private Claim claimOne(
            String runnerId,
            Duration leaseDuration,
            String targetTaskId,
            String targetAttemptId) {
        boolean taskBlank = targetTaskId == null || targetTaskId.isBlank();
        boolean attemptBlank = targetAttemptId == null || targetAttemptId.isBlank();
        if (taskBlank && attemptBlank) {
            return claims.claimNext(runnerId, leaseDuration);
        }
        if (attemptBlank) {
            return claims.claimNext(runnerId, leaseDuration, targetTaskId);
        }
        return claims.claimNext(runnerId, leaseDuration, targetTaskId, targetAttemptId);
    }

    /**
     * Same as {@link #runOne(String, Duration, Duration)}, with optional task and attempt
     * filters and a process-local claim budget. Blank filters keep the wider scan. A null
     * budget does not limit claims. Only a claimNext call that returns null releases a
     * reserved slot. A returned Claim or any exception keeps the slot.
     */
    public RunResult runOne(
            String runnerId,
            Duration leaseDuration,
            Duration heartbeatInterval,
            String targetTaskId,
            String targetAttemptId,
            RunnerClaimBudget claimBudget) {
        validateDurations(leaseDuration, heartbeatInterval);
        if (claimBudget != null && !claimBudget.tryAcquire()) {
            return null;
        }

        Claim claim = claimOne(runnerId, leaseDuration, targetTaskId, targetAttemptId);
        if (claim == null) {
            if (claimBudget != null) {
                claimBudget.release();
            }
            return null;
        }

        claims.markRunning(claim);
        try (Heartbeat heartbeat = startHeartbeat(claim, leaseDuration, heartbeatInterval)) {
            ExecutionRegistrationSnapshotLoader.ExecutionSnapshot snapshot = snapshots.load(claim);
            WorkerExecutor executor = executors.resolve(snapshot);
            WorkerExecutionResult execution = executor.execute(snapshot);
            if (execution == null) {
                throw new IllegalStateException("WORKER_EXECUTOR_RETURNED_NULL");
            }

            Claim currentClaim = heartbeat.stopAndGetCurrentClaim();
            ExecutionResultRequest request = toRequest(snapshot, currentClaim, execution);
            ExecutionResultService.Submission submission = results.submit(currentClaim, request);
            return new RunResult(claim.workItemId(), claim.taskId(), claim.attemptId(),
                    submission.eventId(), submission.disposition(), submission.outcome());
        }
    }

    private Heartbeat startHeartbeat(Claim claim, Duration leaseDuration, Duration interval) {
        return new Heartbeat(claim, leaseDuration, interval);
    }

    private static ExecutionResultRequest toRequest(
            ExecutionRegistrationSnapshotLoader.ExecutionSnapshot snapshot,
            Claim claim,
            WorkerExecutionResult result) {
        String outcome = result.outcome() == WorkerExecutionResult.Outcome.SUCCEEDED
                ? "SUCCEEDED" : "FAILED";
        return new ExecutionResultRequest(
                claim.fencingToken(),
                outcome,
                result.outputContent(),
                result.failureCategory(),
                result.safeErrorCode(),
                snapshot.eventId(),
                snapshot.eventId());
    }

    private static void validateDurations(Duration leaseDuration, Duration heartbeatInterval) {
        if (leaseDuration == null || leaseDuration.isZero() || leaseDuration.isNegative()
                || heartbeatInterval == null || heartbeatInterval.isZero()
                || heartbeatInterval.isNegative()
                || heartbeatInterval.compareTo(leaseDuration) >= 0) {
            throw new IllegalArgumentException("INVALID_RUNNER_LEASE_CONFIGURATION");
        }
        try {
            heartbeatInterval.toNanos();
        } catch (ArithmeticException exception) {
            throw new IllegalArgumentException("INVALID_RUNNER_LEASE_CONFIGURATION", exception);
        }
    }

    public record RunResult(
            long workItemId,
            String taskId,
            String attemptId,
            String resultEventId,
            String disposition,
            String outcome) {}

    private final class Heartbeat implements AutoCloseable {
        private final AtomicReference<Claim> currentClaim;
        private final AtomicBoolean leaseLost = new AtomicBoolean();
        private final ReentrantLock renewalLock = new ReentrantLock();
        private final ScheduledExecutorService scheduler;
        private final ScheduledFuture<?> future;
        private volatile boolean stopped;

        private Heartbeat(Claim initialClaim, Duration leaseDuration, Duration interval) {
            this.currentClaim = new AtomicReference<>(initialClaim);
            ThreadFactory factory = task -> {
                Thread thread = new Thread(task,
                        "worker-execution-heartbeat-" + initialClaim.workItemId());
                thread.setDaemon(true);
                return thread;
            };
            this.scheduler = Executors.newSingleThreadScheduledExecutor(factory);
            this.future = scheduler.scheduleAtFixedRate(
                    () -> renew(leaseDuration), interval.toNanos(), interval.toNanos(),
                    TimeUnit.NANOSECONDS);
        }

        private void renew(Duration leaseDuration) {
            if (stopped || leaseLost.get()) {
                return;
            }
            renewalLock.lock();
            try {
                if (stopped || leaseLost.get()) {
                    return;
                }
                currentClaim.set(claims.renew(currentClaim.get(), leaseDuration));
            } catch (RuntimeException exception) {
                // The Executor may not be safely interruptible. Mark the Claim unusable
                // and suppress result commit once it returns; its isolated output cannot
                // become a committed result without the final Claim-aware transaction.
                leaseLost.set(true);
            } finally {
                renewalLock.unlock();
            }
        }

        private Claim stopAndGetCurrentClaim() {
            stopRenewals();
            if (leaseLost.get()) {
                throw new WorkerExecutionClaimRepository.ClaimFencedException(
                        "WORKER_EXECUTION_CLAIM_FENCED");
            }
            return currentClaim.get();
        }

        private void stopRenewals() {
            stopped = true;
            future.cancel(false);
            scheduler.shutdown();
            renewalLock.lock();
            try {
                // Acquiring the lock waits for any in-flight heartbeat to finish.
            } finally {
                renewalLock.unlock();
            }
        }

        @Override
        public void close() {
            stopRenewals();
        }
    }
}
