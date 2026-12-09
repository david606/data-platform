package com.mtx.dataplatform.platformmanagement.publication.pointer;

import java.util.Optional;

/**
 * Revision 条件更新的结果。冲突时的 {@code diagnostic} 只说明失败后看到的行，
 * 调用方不得用它自动覆盖。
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
