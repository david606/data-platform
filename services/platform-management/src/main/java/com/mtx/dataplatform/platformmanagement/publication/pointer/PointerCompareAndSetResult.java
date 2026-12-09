package com.mtx.dataplatform.platformmanagement.publication.pointer;

import java.util.Optional;

/**
 * <pre>
 * Published Pointer 条件更新结果
 * 用途：表达 Revision CAS 的成功、冲突或 Pointer 不存在三种结果。
 * 1. 只有 APPLIED 表示本次条件更新成功。
 * 2. REVISION_CONFLICT 的 diagnostic 仅用于说明冲突时观察到的行，不能用于自动覆盖。
 * 3. POINTER_NOT_FOUND 表示没有可更新的 Pointer 行。
 * </pre>
 */
public record PointerCompareAndSetResult(
        Outcome outcome,
        Optional<PublishedPointer> diagnostic
) {
    public enum Outcome {
        APPLIED,
        REVISION_CONFLICT,
        POINTER_NOT_FOUND
    }

    public PointerCompareAndSetResult {
        if (outcome == null || diagnostic == null) {
            throw new IllegalArgumentException("compare-and-set result requires outcome and diagnostic");
        }
        if (outcome == Outcome.REVISION_CONFLICT && diagnostic.isEmpty()) {
            throw new IllegalArgumentException("revision conflict requires the observed pointer");
        }
        if (outcome != Outcome.REVISION_CONFLICT && diagnostic.isPresent()) {
            throw new IllegalArgumentException("diagnostic pointer is only present for revision conflict");
        }
    }

    public static PointerCompareAndSetResult applied() {
        return new PointerCompareAndSetResult(Outcome.APPLIED, Optional.empty());
    }

    public static PointerCompareAndSetResult conflict(PublishedPointer observed) {
        return new PointerCompareAndSetResult(Outcome.REVISION_CONFLICT, Optional.of(observed));
    }

    public static PointerCompareAndSetResult notFound() {
        return new PointerCompareAndSetResult(Outcome.POINTER_NOT_FOUND, Optional.empty());
    }
}
