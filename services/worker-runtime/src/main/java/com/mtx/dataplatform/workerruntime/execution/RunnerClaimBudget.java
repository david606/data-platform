package com.mtx.dataplatform.workerruntime.execution;

import java.util.concurrent.atomic.AtomicInteger;

/**
 * 进程内的成功领取次数上限。一次空领取会释放预留名额；
 * 一次成功的领取则会占用名额直到进程结束，即使 Executor 随后失败也不例外。
 */
final class RunnerClaimBudget {

    private final int maxClaims;
    private final AtomicInteger reserved = new AtomicInteger();

    RunnerClaimBudget(int maxClaims) {
        if (maxClaims < 1) {
            throw new IllegalArgumentException("RUNNER_MAX_CLAIMS_INVALID");
        }
        this.maxClaims = maxClaims;
    }

    int maxClaims() {
        return maxClaims;
    }

    boolean tryAcquire() {
        while (true) {
            int current = reserved.get();
            if (current >= maxClaims) {
                return false;
            }
            if (reserved.compareAndSet(current, current + 1)) {
                return true;
            }
        }
    }

    void release() {
        reserved.decrementAndGet();
    }

    boolean isExhausted() {
        return reserved.get() >= maxClaims;
    }
}
