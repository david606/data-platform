package com.mtx.dataplatform.workerruntime.execution.dws;

import com.mtx.dataplatform.contracts.TaskExecutionRequestedPayload.ImmutableReference;
import com.mtx.dataplatform.contracts.window.DwsWindowReference;
import com.mtx.dataplatform.workerruntime.execution.ExecutionRegistrationSnapshotLoader;
import com.mtx.dataplatform.workerruntime.execution.executor.ResolvedExecutionInput;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * 解析 {@code dws-window://{statDate}} 引用，把一个统计窗口作为 Executor 输入。
 *
 * <p><b>本类刻意保持业务无关</b>：它只认识 {@code windowType=STAT_DATE}，
 * 不认识「美团」「订单」「DWS」，也不知道 {@code aggregate_rule_version}。
 * 规则版本由 Executor 常量提供，<b>不进入 ref</b>。这是「DWS 业务逻辑不侵入通用 Worker」
 * 的具体落地方式：通用解析器只把「统计日」这个参数物化成可校验摘要的字节块。</p>
 *
 * <p><b>本类不读 DWD</b>：DWD 的读取范围、去重、分桶全部在业务领域服务
 * {@code DwdOrderDailyAggregateSource} 内。若把「读哪些行、如何去重」搬进平台解析器，
 * 正是要避免的「DWS 逻辑侵入 Worker」，且输入体积会无界。</p>
 *
 * <p><b>摘要校验</b>：{@code inputRef.version} 必须是窗口描述内容的 SHA-256。
 * 重新计算并比对，不一致即失败，<b>不返回内容</b> —— 与
 * {@code OdsRowInputResolver} 的「摘要不匹配就拒绝」保持同一纪律。</p>
 */
@Component
public class DwsWindowInputResolver {

    private static final Logger log = LoggerFactory.getLogger(DwsWindowInputResolver.class);

    private static final String CONTENT_TYPE = "application/json";

    /** 该 ref 是否由本解析器处理。 */
    public static boolean supports(String ref) {
        return ref != null && ref.startsWith(DwsWindowReference.SCHEME);
    }

    /**
     * 解析一个统计窗口引用。
     *
     * @throws DwsWindowResolutionException 引用非法、数量不符或摘要不匹配
     */
    public List<ResolvedExecutionInput> resolve(
            ExecutionRegistrationSnapshotLoader.ExecutionSnapshot snapshot) {
        if (snapshot == null || snapshot.inputRefs() == null || snapshot.inputRefs().size() != 1) {
            throw new DwsWindowResolutionException("DWS_WINDOW_INPUT_REFERENCE_COUNT_INVALID");
        }
        ImmutableReference reference = snapshot.inputRefs().get(0);
        if (reference == null || reference.ref() == null || reference.version() == null) {
            throw new DwsWindowResolutionException("DWS_WINDOW_INPUT_REFERENCE_INVALID");
        }
        final DwsWindowReference target;
        try {
            target = DwsWindowReference.parse(reference.ref());
        } catch (IllegalArgumentException exception) {
            throw new DwsWindowResolutionException(
                    "DWS_WINDOW_INPUT_REFERENCE_UNSUPPORTED:" + exception.getMessage(), exception);
        }

        String content = DwsWindowReference.canonicalWindowJson(target.statDate());
        String digest = DwsWindowReference.version(target.statDate());
        if (!digest.equals(reference.version())) {
            // 内容与声明的版本不一致：不返回内容，避免下游基于不可信窗口做聚合。
            throw new DwsWindowResolutionException("DWS_WINDOW_CONTENT_DIGEST_MISMATCH");
        }
        log.debug("DWS window resolved: statDate={}", target.statDate());
        return List.of(new ResolvedExecutionInput(
                reference.ref(), reference.version(), CONTENT_TYPE,
                content.getBytes(StandardCharsets.UTF_8)));
    }

    /** 统计窗口解析失败。 */
    public static class DwsWindowResolutionException extends RuntimeException {
        public DwsWindowResolutionException(String message) {
            super(message);
        }

        public DwsWindowResolutionException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
