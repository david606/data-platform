package com.mtx.dataplatform.dataservice.queryexecution;

import java.time.Duration;
import java.util.Objects;
import java.util.function.LongSupplier;

/**
 * 基于单调时钟的不可变执行时长预算。
 *
 * <p>对象保存起始时刻和允许时长，而不是计算可能溢出的绝对截止时间；
 * 通过单调时钟经过时长判断剩余预算，不受系统墙上时钟调整影响。</p>
 */
public final class QueryExecutionDeadline {

    private final long startedAtNanos;
    private final long budgetNanos;
    private final LongSupplier nanoTime;

    private QueryExecutionDeadline(Duration budget, LongSupplier nanoTime) {
        Objects.requireNonNull(budget, "budget");
        this.nanoTime = Objects.requireNonNull(nanoTime, "nanoTime");
        if (budget.isZero() || budget.isNegative()) {
            throw new IllegalArgumentException("budget must be positive");
        }
        this.startedAtNanos = nanoTime.getAsLong();
        this.budgetNanos = budget.toNanos();
    }

    public static QueryExecutionDeadline start(Duration budget) {
        return new QueryExecutionDeadline(budget, System::nanoTime);
    }

    /**
     * 使用调用方提供的单调时钟创建预算，便于测试在不等待真实时间的情况下推进剩余预算。
     * 生产入口仍使用 {@link #start(Duration)} 绑定 {@link System#nanoTime()}。
     */
    public static QueryExecutionDeadline start(Duration budget, LongSupplier nanoTime) {
        return new QueryExecutionDeadline(budget, nanoTime);
    }

    /**
     * 在保持原始入口时刻和同一单调时钟的前提下收紧预算。
     * 预算变短时返回新对象，避免改写已经交给前置阶段的实例；
     * 预算没有变短时返回当前实例，调用方继续传递这一份，而不是重新 start 一份完整预算。
     */
    public QueryExecutionDeadline withMaximumDuration(Duration maximumDuration) {
        Objects.requireNonNull(maximumDuration, "maximumDuration");
        if (maximumDuration.isZero() || maximumDuration.isNegative()) {
            throw new IllegalArgumentException("maximumDuration must be positive");
        }
        long maximumNanos = maximumDuration.toNanos();
        if (maximumNanos >= budgetNanos) {
            return this;
        }
        return new QueryExecutionDeadline(startedAtNanos, maximumNanos, nanoTime);
    }

    private QueryExecutionDeadline(long startedAtNanos, long budgetNanos, LongSupplier nanoTime) {
        this.startedAtNanos = startedAtNanos;
        this.budgetNanos = budgetNanos;
        this.nanoTime = Objects.requireNonNull(nanoTime, "nanoTime");
    }

    /** 返回剩余纳秒；预算耗尽后固定返回零。 */
    public long remainingNanos() {
        long elapsed = nanoTime.getAsLong() - startedAtNanos;
        if (elapsed <= 0) {
            return budgetNanos;
        }
        return elapsed >= budgetNanos ? 0 : budgetNanos - elapsed;
    }

    /** 毫秒按向下取整，避免把不足一毫秒的预算扩大后交给下游。 */
    public long remainingMillis() {
        return remainingNanos() / 1_000_000L;
    }

    public boolean isExpired() {
        return remainingNanos() == 0;
    }
}
