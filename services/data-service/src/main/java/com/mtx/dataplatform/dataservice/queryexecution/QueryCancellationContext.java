package com.mtx.dataplatform.dataservice.queryexecution;

import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 保存单次查询执行的取消请求，独立于不可变的 Deadline。
 *
 * <p>取消原因采用首次成功写入优先策略，保证并发取消时原因稳定且操作幂等。
 * 此状态只表示收到了取消请求，不表示驱动已调用取消、服务端已停止执行，
 * 也不表示连接或其他资源已经安全回收。</p>
 */
public final class QueryCancellationContext {

    private final AtomicReference<QueryCancellationReason> reason = new AtomicReference<>();

    /** 首次取消返回 true；已有取消原因时返回 false，且不覆盖原原因。 */
    public boolean cancel(QueryCancellationReason cancellationReason) {
        return reason.compareAndSet(null, Objects.requireNonNull(cancellationReason, "cancellationReason"));
    }

    public boolean isCancellationRequested() {
        return reason.get() != null;
    }

    /** 未请求取消时返回 null；请求取消后返回首次成功写入的原因。 */
    public QueryCancellationReason reason() {
        return reason.get();
    }
}
