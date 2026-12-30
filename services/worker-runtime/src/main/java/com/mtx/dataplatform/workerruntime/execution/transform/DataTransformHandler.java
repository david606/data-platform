package com.mtx.dataplatform.workerruntime.execution.transform;

import com.mtx.dataplatform.workerruntime.execution.executor.WorkerExecutionResult;

/**
 * 一条已注册的 {@code DATA_TRANSFORM} 转换。
 *
 * <p>平台只按 {@code transformId} 分派。渠道规则、Lookup 与输出结构留在实现类中。
 * 实现不得接触 Claim、Writer 或发布控制。</p>
 *
 * <p>实现类声明为 Spring 组件（{@code @Component} 及其派生注解），由容器按本接口收集。
 * 构造器必须是 {@code (ObjectMapper, Lookup)}；对应 Lookup Bean 不存在时不注册该 Handler。</p>
 */
public interface DataTransformHandler {

    /** 与 {@code DataTransformReference} 中 {@code transformId} 段逐字相等。 */
    String transformId();

    /**
     * 把命令中的业务键转成 Executor 输出。
     *
     * @param orderId 规范化命令 JSON 的 {@code orderId}；富友候选头实际是 {@code orderNo}
     */
    WorkerExecutionResult transform(String orderId);
}
