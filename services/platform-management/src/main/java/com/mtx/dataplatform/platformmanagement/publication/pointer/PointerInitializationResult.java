package com.mtx.dataplatform.platformmanagement.publication.pointer;

/**
 * 初始化 Published Pointer 的结果。
 *
 * <p>{@link Outcome#CREATED} 表示本次插入了初始行。
 * {@link Outcome#ALREADY_EXISTS} 表示主键冲突，本次没有更新任何列。
 * {@code pointer} 是调用结束后读到的当前行；并发 CAS 可能已经把它从初始状态向前推进。
 */
public record PointerInitializationResult(
        Outcome outcome,
        PublishedPointer pointer
) {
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
