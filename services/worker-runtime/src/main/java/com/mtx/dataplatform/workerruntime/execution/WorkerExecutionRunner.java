package com.mtx.dataplatform.workerruntime.execution;

import com.mtx.dataplatform.workerruntime.execution.claim.WorkerExecutionClaimRepository;
import com.mtx.dataplatform.workerruntime.execution.claim.WorkerExecutionClaimRepository.Claim;
import com.mtx.dataplatform.workerruntime.execution.dws.DwsWindowInputResolver;
import com.mtx.dataplatform.workerruntime.execution.executor.ResolvedExecutionInput;
import com.mtx.dataplatform.workerruntime.execution.executor.WorkerExecutionContext;
import com.mtx.dataplatform.workerruntime.execution.executor.WorkerExecutionResult;
import com.mtx.dataplatform.workerruntime.execution.executor.WorkerExecutor;
import com.mtx.dataplatform.workerruntime.execution.executor.WorkerExecutorRegistry;
import com.mtx.dataplatform.workerruntime.execution.ods.OdsRowInputResolver;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.List;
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
 * database transaction while an Executor runs. Executors receive an immutable
 * Registration snapshot plus input bytes verified against the trusted Ingestion service;
 * output persistence and the final fenced commit remain behind their dedicated services.
 */
@Service
public class WorkerExecutionRunner {

    private final WorkerExecutionClaimRepository claims;
    private final ExecutionRegistrationSnapshotLoader snapshots;
    private final WorkerExecutorRegistry executors;
    private final IngestionRawPayloadResolver rawPayloadResolver;
    private final OdsRowInputResolver odsRowInputResolver;
    private final DwsWindowInputResolver dwsWindowInputResolver;
    private final ClaimAwareExecutionResultService results;

    public WorkerExecutionRunner(
            WorkerExecutionClaimRepository claims,
            ExecutionRegistrationSnapshotLoader snapshots,
            WorkerExecutorRegistry executors,
            IngestionRawPayloadResolver rawPayloadResolver,
            OdsRowInputResolver odsRowInputResolver,
            DwsWindowInputResolver dwsWindowInputResolver,
            ClaimAwareExecutionResultService results) {
        this.claims = claims;
        this.snapshots = snapshots;
        this.executors = executors;
        this.rawPayloadResolver = rawPayloadResolver;
        this.odsRowInputResolver = odsRowInputResolver;
        this.dwsWindowInputResolver = dwsWindowInputResolver;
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
            // 网络/存储读取发生在快照加载之后、Executor 执行之前，不持有数据库事务。
            // 只有通过固定来源与摘要校验的输入才会进入执行上下文。
            //
            // 分派规则（E3-01 引入）：inputRef 的 scheme 决定由哪个解析器负责。
            //   ingestion-record/.../raw-payload → 从 Ingestion HTTP 拉原始报文（既有行为）
            //   ods-row://...                     → 从 Doris ODS 读一行（DWD/DIM 转换使用）
            //   dws-window://...                  → 物化一个统计窗口参数（DWS 聚合使用，E5-01-03）
            // 三个解析器互不干扰；未知 scheme 由原始报文解析器按其原有错误码拒绝，
            // 保持既有 ODS 链路的失败语义不变。
            var resolvedInputs = resolveInputs(snapshot);
            WorkerExecutionContext context = new WorkerExecutionContext(snapshot, resolvedInputs);
            WorkerExecutionResult execution = executor.execute(context);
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

    /**
     * 按 inputRef 的 scheme 选择输入解析器。
     *
     * <p>未识别的 scheme 交给原始报文解析器处理，由其返回既有的
     * {@code INGESTION_INPUT_REFERENCE_UNSUPPORTED}，不改变 ODS 链路的失败语义。</p>
     *
     * <p>这是本类唯一为 DWS 增加的平台通用分派逻辑：只按 scheme 前缀选解析器，
     * 不含任何窗口语义、聚合规则或业务标识。业务聚合规则在订单 DWS Executor 内。</p>
     */
    private List<ResolvedExecutionInput> resolveInputs(
            ExecutionRegistrationSnapshotLoader.ExecutionSnapshot snapshot) {
        if (snapshot != null && snapshot.inputRefs() != null && !snapshot.inputRefs().isEmpty()) {
            var first = snapshot.inputRefs().get(0);
            if (first != null && OdsRowInputResolver.supports(first.ref())) {
                return odsRowInputResolver.resolve(snapshot);
            }
            if (first != null && DwsWindowInputResolver.supports(first.ref())) {
                return dwsWindowInputResolver.resolve(snapshot);
            }
        }
        return rawPayloadResolver.resolve(snapshot);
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
