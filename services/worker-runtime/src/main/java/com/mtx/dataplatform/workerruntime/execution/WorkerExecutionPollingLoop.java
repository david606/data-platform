package com.mtx.dataplatform.workerruntime.execution;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Owns the bounded polling and lifecycle around the one-item execution runner.
 *
 * The poller only dispatches work when a worker slot is available. Each worker makes
 * one durable claim attempt, so an empty queue cannot turn into a tight polling loop.
 * Shutdown stops new dispatch first and then gives in-flight executions a bounded
 * opportunity to finish; unfinished Claims remain recoverable through their leases.
 */
@Component
@ConditionalOnProperty(prefix = "worker-runtime.runner", name = "enabled", havingValue = "true")
public class WorkerExecutionPollingLoop implements SmartLifecycle {
    private static final Logger log = LoggerFactory.getLogger(WorkerExecutionPollingLoop.class);

    private final WorkerExecutionRunner runner;
    private final Duration pollDelay;
    private final int maxConcurrency;
    private final Duration leaseDuration;
    private final Duration heartbeatInterval;
    private final Duration shutdownTimeout;
    private final String targetTaskId;
    private final String targetAttemptId;
    private final RunnerClaimBudget claimBudget;
    private final String runnerId = "worker-runtime-" + UUID.randomUUID();
    private final AtomicBoolean running = new AtomicBoolean();
    private final AtomicBoolean claimPollingStopped = new AtomicBoolean();
    private final AtomicInteger inFlight = new AtomicInteger();

    private volatile ScheduledExecutorService poller;
    private volatile ThreadPoolExecutor workers;

    public WorkerExecutionPollingLoop(
            WorkerExecutionRunner runner,
            Duration pollDelay,
            int maxConcurrency,
            Duration leaseDuration,
            Duration heartbeatInterval,
            Duration shutdownTimeout) {
        this(runner, pollDelay, maxConcurrency, leaseDuration, heartbeatInterval, shutdownTimeout, "", "", "");
    }

    public WorkerExecutionPollingLoop(
            WorkerExecutionRunner runner,
            Duration pollDelay,
            int maxConcurrency,
            Duration leaseDuration,
            Duration heartbeatInterval,
            Duration shutdownTimeout,
            String targetTaskId,
            String maxClaims) {
        this(runner, pollDelay, maxConcurrency, leaseDuration, heartbeatInterval,
                shutdownTimeout, targetTaskId, "", maxClaims);
    }

    @Autowired
    public WorkerExecutionPollingLoop(
            WorkerExecutionRunner runner,
            @Value("${worker-runtime.runner.poll-delay:1000ms}") Duration pollDelay,
            @Value("${worker-runtime.runner.max-concurrency:1}") int maxConcurrency,
            @Value("${worker-runtime.runner.lease-duration}") Duration leaseDuration,
            @Value("${worker-runtime.runner.heartbeat-interval}") Duration heartbeatInterval,
            @Value("${worker-runtime.runner.shutdown-timeout:30s}") Duration shutdownTimeout,
            @Value("${worker-runtime.runner.target-task-id:}") String targetTaskId,
            @Value("${worker-runtime.runner.target-attempt-id:}") String targetAttemptId,
            @Value("${worker-runtime.runner.max-claims:}") String maxClaims) {
        this.runner = runner;
        this.pollDelay = requirePositive(pollDelay, "RUNNER_POLL_DELAY_INVALID");
        this.maxConcurrency = maxConcurrency;
        this.leaseDuration = requirePositive(leaseDuration, "RUNNER_LEASE_DURATION_INVALID");
        this.heartbeatInterval = requirePositive(
                heartbeatInterval, "RUNNER_HEARTBEAT_INTERVAL_INVALID");
        this.shutdownTimeout = requirePositive(shutdownTimeout, "RUNNER_SHUTDOWN_TIMEOUT_INVALID");
        this.targetTaskId = normalizeTargetIdentity(targetTaskId, "RUNNER_TARGET_TASK_ID_INVALID");
        this.targetAttemptId = normalizeTargetIdentity(targetAttemptId, "RUNNER_TARGET_ATTEMPT_ID_INVALID");
        if (this.targetAttemptId != null && this.targetTaskId == null) {
            throw new IllegalArgumentException("RUNNER_TARGET_ATTEMPT_REQUIRES_TASK");
        }
        this.claimBudget = parseMaxClaims(maxClaims);
        if (maxConcurrency < 1 || maxConcurrency > 256
                || heartbeatInterval.compareTo(leaseDuration) >= 0) {
            throw new IllegalArgumentException("RUNNER_CONFIGURATION_INVALID");
        }
        try {
            if (pollDelay.toMillis() < 1 || shutdownTimeout.toMillis() < 1) {
                throw new IllegalArgumentException("RUNNER_DURATION_TOO_SMALL");
            }
            pollDelay.toMillis();
            shutdownTimeout.toMillis();
        } catch (ArithmeticException exception) {
            throw new IllegalArgumentException("RUNNER_DURATION_OUT_OF_RANGE", exception);
        }
    }

    @Override
    public synchronized void start() {
        if (!running.compareAndSet(false, true)) {
            return;
        }
        ThreadFactory pollerFactory = daemonFactory("worker-runner-poller");
        ThreadFactory workerFactory = daemonFactory("worker-runner-" + runnerId);
        workers = new ThreadPoolExecutor(
                maxConcurrency, maxConcurrency, 0L, TimeUnit.MILLISECONDS,
                new SynchronousQueue<>(), workerFactory, new ThreadPoolExecutor.AbortPolicy());
        poller = java.util.concurrent.Executors.newSingleThreadScheduledExecutor(pollerFactory);
        poller.scheduleWithFixedDelay(
                this::dispatchAvailableSlots, 0, pollDelay.toMillis(), TimeUnit.MILLISECONDS);
        log.info("Worker Runner polling started: runnerId={}, maxConcurrency={}, pollDelay={}, maxClaims={}",
                runnerId, maxConcurrency, pollDelay, claimBudget == null ? "unlimited" : claimBudget.maxClaims());
    }

    private void dispatchAvailableSlots() {
        if (!running.get()) {
            return;
        }
        if (claimBudget != null && claimBudget.isExhausted()) {
            stopFurtherClaimPolling();
            return;
        }
        while (running.get() && reserveSlot()) {
            if (claimBudget != null && claimBudget.isExhausted()) {
                inFlight.decrementAndGet();
                stopFurtherClaimPolling();
                return;
            }
            try {
                workers.execute(() -> {
                    try {
                        if (targetTaskId == null && targetAttemptId == null && claimBudget == null) {
                            runner.runOne(runnerId, leaseDuration, heartbeatInterval);
                        } else {
                            runner.runOne(
                                    runnerId, leaseDuration, heartbeatInterval,
                                    targetTaskId, targetAttemptId, claimBudget);
                        }
                    } catch (RuntimeException exception) {
                        // Keep the polling loop alive; durable Claim state and lease recovery
                        // determine whether this Work Item can be attempted again.
                        //
                        // 诊断修复（E2-02-02）：原实现只记录异常类名，丢弃 message 与堆栈，
                        // 导致执行失败无法定位根因（见 E2-02-02 报告：IllegalArgumentException 无上下文）。
                        // 这里补充 message 与异常链，仍保持「不中断轮询」的原语义。
                        log.warn("Worker Runner invocation ended: {}",
                                exception.getMessage(), exception);
                    } finally {
                        inFlight.decrementAndGet();
                    }
                });
            } catch (RejectedExecutionException exception) {
                inFlight.decrementAndGet();
                if (running.get()) {
                    log.warn("Worker Runner dispatch was rejected by the bounded worker pool");
                }
                return;
            }
        }
    }

    private boolean reserveSlot() {
        while (true) {
            int current = inFlight.get();
            if (current >= maxConcurrency) {
                return false;
            }
            if (inFlight.compareAndSet(current, current + 1)) {
                return true;
            }
        }
    }

    private static ThreadFactory daemonFactory(String prefix) {
        AtomicInteger sequence = new AtomicInteger();
        return task -> {
            Thread thread = new Thread(task, prefix + "-" + sequence.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        };
    }

    private void stopFurtherClaimPolling() {
        if (!claimPollingStopped.compareAndSet(false, true)) {
            return;
        }
        ScheduledExecutorService currentPoller = poller;
        if (currentPoller != null) {
            currentPoller.shutdown();
        }
        log.info("Worker Runner reached the claim limit and stopped polling: runnerId={}", runnerId);
    }

    private static String normalizeTargetIdentity(String value, String tooLongCode) {
        if (value == null || value.isBlank()) {
            return null;
        }
        if (value.length() > 64) {
            throw new IllegalArgumentException(tooLongCode);
        }
        return value;
    }

    private static RunnerClaimBudget parseMaxClaims(String maxClaims) {
        if (maxClaims == null || maxClaims.isBlank()) {
            return null;
        }
        try {
            int parsed = Integer.parseInt(maxClaims.trim());
            if (parsed < 1) {
                throw new IllegalArgumentException("RUNNER_MAX_CLAIMS_INVALID");
            }
            return new RunnerClaimBudget(parsed);
        } catch (NumberFormatException exception) {
            throw new IllegalArgumentException("RUNNER_MAX_CLAIMS_INVALID", exception);
        }
    }

    private static Duration requirePositive(Duration value, String errorCode) {
        if (value == null || value.isZero() || value.isNegative()) {
            throw new IllegalArgumentException(errorCode);
        }
        return value;
    }

    @Override
    public synchronized void stop() {
        if (!running.compareAndSet(true, false)) {
            return;
        }
        ScheduledExecutorService currentPoller = poller;
        ThreadPoolExecutor currentWorkers = workers;
        if (currentPoller != null) {
            currentPoller.shutdownNow();
        }
        if (currentWorkers != null) {
            currentWorkers.shutdown();
            try {
                if (!currentWorkers.awaitTermination(
                        shutdownTimeout.toMillis(), TimeUnit.MILLISECONDS)) {
                    log.warn("Worker Runner shutdown deadline elapsed; interrupting remaining workers");
                    currentWorkers.shutdownNow();
                }
            } catch (InterruptedException exception) {
                currentWorkers.shutdownNow();
                Thread.currentThread().interrupt();
            }
        }
        log.info("Worker Runner polling stopped: runnerId={}, inFlight={}",
                runnerId, inFlight.get());
    }

    @Override
    public void stop(Runnable callback) {
        try {
            stop();
        } finally {
            callback.run();
        }
    }

    @Override
    public boolean isRunning() {
        return running.get();
    }

    @Override
    public boolean isAutoStartup() {
        return true;
    }

    @Override
    public int getPhase() {
        // Start late and stop early relative to the other application lifecycle components.
        return Integer.MAX_VALUE - 100;
    }
}
