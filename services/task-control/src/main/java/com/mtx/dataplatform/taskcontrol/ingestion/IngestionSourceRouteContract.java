package com.mtx.dataplatform.taskcontrol.ingestion;

import java.util.UUID;
import java.util.regex.Pattern;

/**
 * 来源路由字段格式的唯一契约定义。
 *
 * <p>用途：{@code task-control.ingestion.routes} 的字段格式此前在至少两处各自硬编码——
 * 启动期校验 {@link IngestionSourceRouteValidator} 与运行期事件校验
 * {@link IngestionRecordAcceptedService} 各写一份正则。两份规则一旦漂移，就会出现
 * 「启动能过、运行被拒」或反之。本类把 sourceId、pipelineId、pipelineVersion、taskType
 * 四条规则收敛为单一来源。</p>
 *
 * <p>与 CI 的关系：CI 通过 {@code TASKCONTROL_INGESTION_ROUTES_<SOURCE>_PIPELINEID} 等环境变量
 * 注入路由，取值来自 Pipeline 服务的 {@code UUID.randomUUID().toString()}（即规范小写 UUID）。
 * CI 不复制本类的正则，而由 {@code IngestionSourceRouteCiContractTest} 用与 CI 完全相同的
 * 变量名、绑定路径和取值跑一遍真实绑定加启动期校验，因此「CI 注入的值能否被接受」
 * 由测试保证，而不是由文档保证。</p>
 *
 * <p>本类只描述格式，不决定业务语义，也不做隐式规范化：不 trim、不改大小写。</p>
 */
final class IngestionSourceRouteContract {

    /**
     * 合法 sourceId 的唯一口径。
     *
     * <p>配置 key 与事件正文 {@code payload.sourceId} 必须同时满足本规则，否则两侧永远无法匹配。
     * 含 {@code .} 与 {@code :} 的 sourceId 是合法的，只是写在 YAML 中需要用方括号转义。</p>
     */
    static final Pattern SOURCE_ID = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._:-]{0,127}");

    /** pipelineVersion 必须是显式不可变版本，形如 {@code v1}。 */
    static final Pattern PIPELINE_VERSION = Pattern.compile("v[1-9][0-9]{0,18}");

    /** 错误信息中使用的 pipelineId 期望形态说明。 */
    static final String PIPELINE_ID_DESCRIPTION = "规范 UUID（8-4-4-4-12）";

    /** taskType 必须与某个已注册 WorkerExecutor 的 taskType 精确相等。 */
    static final Pattern TASK_TYPE = Pattern.compile("[A-Za-z0-9._:-]{1,64}");

    private IngestionSourceRouteContract() {
    }

    static boolean isSourceId(String value) {
        return value != null && SOURCE_ID.matcher(value).matches();
    }

    /**
     * 是否为可接受的 pipelineId。
     *
     * <p>判定口径：{@link UUID#fromString} 能解析，且解析出的规范文本与原文大小写无关地相等。
     * 因此「去掉连字符」「位数不足」「带花括号」「带多余字符」都会被拒绝，
     * 而不是被静默修正成一个看起来合法的 UUID。</p>
     */
    static boolean isPipelineId(String value) {
        if (value == null) {
            return false;
        }
        try {
            return UUID.fromString(value).toString().equalsIgnoreCase(value);
        } catch (IllegalArgumentException exception) {
            return false;
        }
    }

    static boolean isPipelineVersion(String value) {
        return value != null && PIPELINE_VERSION.matcher(value).matches();
    }

    static boolean isTaskType(String value) {
        return value != null && TASK_TYPE.matcher(value).matches();
    }

    /**
     * 是否为「全部字段留空」的占位路由。
     *
     * <p>为什么需要识别这种形态：{@code deploy/compose/compose.yaml} 为可选的 CI 路由声明了
     * {@code ${VAR:-}} 形式的环境变量。即使宿主机完全没有提供取值，容器内也会存在
     * <b>空字符串</b>环境变量；Spring 的 relaxed binding 会把它们绑定成一条真实存在的
     * {@code cie2e} 路由，其三个字段全为空。若不识别，任何未配置该可选路由的部署都会在启动期失败。</p>
     *
     * <p>这不是放宽校验：三个字段全空的路由不可能承载任何事件，语义上等同于「未配置」。
     * 只要有一个字段非空（例如只配了 pipelineId），就是真实配置错误，仍然失败关闭。</p>
     */
    static boolean isUnconfiguredPlaceholder(IngestionSourceRoutes.Route route) {
        return route != null
                && isBlank(route.pipelineId())
                && isBlank(route.pipelineVersion())
                && isBlank(route.taskType());
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
