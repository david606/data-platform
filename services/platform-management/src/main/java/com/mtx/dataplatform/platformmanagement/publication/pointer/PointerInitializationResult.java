package com.mtx.dataplatform.platformmanagement.publication.pointer;

/**
 * <pre>
 * Published Pointer 初始化结果
 * 用途：区分本次是否插入初始 Pointer，并返回操作结束时观察到的当前行。
 * 1. CREATED 表示本次创建 revision 为 0 的初始行。
 * 2. ALREADY_EXISTS 表示主键冲突且没有更新既有行。
 * 3. 返回的 Pointer 可能已被并发 CAS 推进，不保证仍是初始状态。
 * </pre>
 */
public record PointerInitializationResult(
        Outcome outcome,
        PublishedPointer pointer
) {
    /**
     * <pre>
     * Pointer 初始化处理结果枚举
     * 用途：区分本次创建初始行和检测到既有行两种情况。
     * </pre>
     */
    public enum Outcome {
        CREATED,
        ALREADY_EXISTS
    }

    public PointerInitializationResult {
        if (outcome == null || pointer == null) {
            throw new IllegalArgumentException("initialization result requires outcome and pointer");
        }
    }
}
