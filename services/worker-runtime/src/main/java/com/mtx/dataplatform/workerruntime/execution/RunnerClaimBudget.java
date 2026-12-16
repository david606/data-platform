package com.mtx.dataplatform.workerruntime.execution;

import java.util.concurrent.atomic.AtomicInteger;

/**
 * Process-local cap on successful claims. An empty claim releases the reservation.
 * A successful claim keeps it for the rest of the process, including executor failure.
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
