package com.mtx.dataplatform.taskcontrol.ingestion;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.EnumerablePropertySource;
import org.springframework.core.env.Environment;
import org.springframework.core.env.PropertySource;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 在应用启动时校验来源路由配置，使配置错误在启动期暴露而不是在第一条事件到达时。
 *
 * <p>用途：{@code task-control.ingestion.routes} 现在可以写在 YAML 中，配置项数量会随业务增长。
 * 如果一条路由的 pipelineId 不是 UUID、版本不是 {@code vN}、或 taskType 非法，
 * 问题应该出现在部署阶段，而不是线上第一笔回调。</p>
 *
 * <p>校验口径与运行期 {@link IngestionRecordAcceptedService} 的 {@code requireRoute} 完全一致，
 * 不额外引入更严格的规则，避免「启动能过、运行被拒」或反之。两者共用
 * {@link IngestionSourceRoutes#SOURCE_ID_PATTERN} 作为 sourceId 的唯一合法口径。</p>
 *
 * <p><b>为什么还要检查「原始配置 key」</b>（易误解行为，本类最重要的一段）：Spring 把 Map 的 key
 * 当成属性路径处理，因此含 {@code .} 的 key 会被拆成多级路径。实测结果（见
 * {@code IngestionSourceRoutesBindingTest}）：</p>
 * <ul>
 *   <li>{@code e2e.payment}（未转义）：整条路由被<b>静默丢弃</b>，绑定结果为空；</li>
 *   <li>{@code e2e:payment}（未转义）：key 被<b>静默改写</b>成 {@code e2epayment}；</li>
 *   <li>{@code "[e2e.payment]"}、{@code "[e2e:payment]"}：按原文正确绑定。</li>
 * </ul>
 * <p>前两种情况不会抛异常，也不会让 {@link IngestionSourceRoutes} 出现任何异常值——只会让某条
 * 路由「悄悄不存在」。因此本类额外比对「配置源里出现的原始 key」与「实际绑定出的 key」，
 * 一旦发现某个原始 key 没有对应绑定结果，就判定为配置错误并让启动失败。</p>
 *
 * <p>失败关闭：任何一条路由非法、或被静默丢弃/改写，都会抛 {@link IllegalStateException}
 * 使启动失败。空配置是合法的（例如不接收外部事件的部署），但会打印告警，提醒该服务当前
 * 不会创建任何任务。</p>
 */
@Component
public class IngestionSourceRouteValidator implements InitializingBean {

    private static final Logger log = LoggerFactory.getLogger(IngestionSourceRouteValidator.class);

    private static final Pattern PIPELINE_VERSION = IngestionSourceRouteContract.PIPELINE_VERSION;
    private static final Pattern TASK_TYPE = IngestionSourceRouteContract.TASK_TYPE;

    /** 路由在配置源中的完整前缀；用于还原「原始 key」。 */
    private static final String ROUTES_PREFIX = "task-control.ingestion.routes";

    private final IngestionSourceRoutes routes;
    private final Environment environment;

    @Autowired
    public IngestionSourceRouteValidator(IngestionSourceRoutes routes, Environment environment) {
        this.routes = routes;
        this.environment = environment;
    }

    /**
     * 不依赖 Spring 环境的手工装配入口，供纯单元测试使用。
     *
     * <p>没有 {@link Environment} 时跳过「原始 key 比对」，其余校验口径与生产完全一致。</p>
     */
    public IngestionSourceRouteValidator(IngestionSourceRoutes routes) {
        this(routes, null);
    }

    @Override
    public void afterPropertiesSet() {
        Map<String, IngestionSourceRoutes.Route> configured = routes.getRoutes();
        // Compose 用 ${VAR:-} 声明可选路由，因此「宿主机未提供取值」在容器内表现为三个空字符串，
        // 会被绑定成一条字段全空的真实路由。这类占位路由语义上等于「未配置」，先剔除再做格式校验，
        // 否则任何未启用该可选路由的部署都无法启动。字段只配了一半的情况不会被剔除。
        Map<String, IngestionSourceRoutes.Route> effective = withoutUnconfiguredPlaceholders(configured);
        if (effective.size() != configured.size()) {
            log.info("忽略未配置取值的占位路由（字段全空）：{}", placeholderSourceIds(configured, effective));
        }

        if (effective.isEmpty()) {
            log.warn("task-control.ingestion.routes 未配置任何来源路由：本服务不会把 Ingestion 事件转为任务。"
                    + "如需接收外部事件，请在配置中登记 sourceId → pipeline/taskType。");
            // 仍要检查「配了但被静默丢弃」的情况：此时绑定结果为空，但配置源里确实有 key。
            rejectSilentlyDroppedKeys(configured);
            return;
        }

        List<String> problems = new ArrayList<>();
        for (Map.Entry<String, IngestionSourceRoutes.Route> entry : effective.entrySet()) {
            String sourceId = entry.getKey();
            IngestionSourceRoutes.Route route = entry.getValue();
            if (sourceId == null || sourceId.isBlank()) {
                problems.add("<blank sourceId>");
                continue;
            }
            String problem = validate(sourceId, route);
            if (problem != null) {
                problems.add(sourceId + ": " + problem);
            }
        }
        if (!problems.isEmpty()) {
            throw new IllegalStateException(
                    "INGESTION_SOURCE_ROUTE_INVALID: " + String.join("; ", problems)
                            + " — 期望 pipelineId 为 " + IngestionSourceRouteContract.PIPELINE_ID_DESCRIPTION
                            + "、pipelineVersion 形如 v1、taskType 匹配 "
                            + TASK_TYPE.pattern() + "、sourceId 匹配 "
                            + IngestionSourceRouteContract.SOURCE_ID.pattern());
        }
        rejectSilentlyDroppedKeys(configured);
        log.info("Ingestion source routes configured: {}", effective.keySet());
    }

    /** 返回剔除「字段全空」占位路由后的副本，保持配置顺序。 */
    private static Map<String, IngestionSourceRoutes.Route> withoutUnconfiguredPlaceholders(
            Map<String, IngestionSourceRoutes.Route> configured) {
        Map<String, IngestionSourceRoutes.Route> effective = new LinkedHashMap<>(configured);
        effective.entrySet().removeIf(entry -> IngestionSourceRouteContract.isUnconfiguredPlaceholder(entry.getValue()));
        return effective;
    }

    private static Set<String> placeholderSourceIds(Map<String, IngestionSourceRoutes.Route> configured,
                                                    Map<String, IngestionSourceRoutes.Route> effective) {
        Set<String> placeholders = new LinkedHashSet<>(configured.keySet());
        placeholders.removeAll(effective.keySet());
        return placeholders;
    }

    /**
     * 比对「配置源中出现的原始 key」与「实际绑定出的 key」，捕获被 Spring 静默丢弃或改写的路由。
     *
     * <p>只扫描可枚举的配置源（YAML / properties），不处理系统环境变量：环境变量的 key 会先被
     * relaxed binding 规范化，无法还原原文，其限制见 {@link IngestionSourceRoutes} 的类注释。</p>
     */
    private void rejectSilentlyDroppedKeys(Map<String, IngestionSourceRoutes.Route> bound) {
        if (environment == null) {
            return;
        }
        Set<String> rawKeys = rawConfiguredSourceIds();
        if (rawKeys.isEmpty()) {
            return;
        }
        Set<String> dropped = new LinkedHashSet<>(rawKeys);
        dropped.removeAll(bound.keySet());
        if (dropped.isEmpty()) {
            return;
        }
        throw new IllegalStateException(
                "INGESTION_SOURCE_ROUTE_KEY_MISBOUND: " + String.join(", ", dropped)
                        + " — 这些 key 在配置源中存在，但没有绑定出对应路由。"
                        + "Spring 会把 Map key 当成属性路径：含 \".\" 的 key 会被静默丢弃，"
                        + "含 \":\" 的 key 会被静默改写。"
                        + "请改用方括号转义，例如 \"[e2e.payment]\": 与 \"[e2e:payment]\":；"
                        + "含特殊字符的 sourceId 不要用环境变量表达。"
                        + "已成功绑定：" + bound.keySet());
    }

    /** 从可枚举配置源还原 {@code task-control.ingestion.routes} 下出现过的原始 key。 */
    private Set<String> rawConfiguredSourceIds() {
        Set<String> keys = new LinkedHashSet<>();
        if (!(environment instanceof ConfigurableEnvironment configurableEnvironment)) {
            // 非标准 Environment（如测试替身）无法枚举配置源，跳过原始 key 比对。
            return keys;
        }
        for (PropertySource<?> source : configurableEnvironment.getPropertySources()) {
            if (!(source instanceof EnumerablePropertySource<?> enumerable)) {
                continue;
            }
            for (String name : enumerable.getPropertyNames()) {
                String key = rawSourceIdOf(name);
                if (key != null && !key.isBlank()) {
                    keys.add(key);
                }
            }
        }
        return keys;
    }

    /**
     * 从属性全名还原一级 key。
     *
     * <p>转义写法在配置源里保留为 {@code routes[e2e.payment].pipeline-id}，未转义写法则是
     * {@code routes.e2e.payment.pipeline-id}（此时只能取到第一段 {@code e2e}）——
     * 后者正是需要被检出的形态。</p>
     */
    static String rawSourceIdOf(String propertyName) {
        if (propertyName == null || !propertyName.startsWith(ROUTES_PREFIX)) {
            return null;
        }
        String rest = propertyName.substring(ROUTES_PREFIX.length());
        if (rest.isEmpty()) {
            return null;
        }
        if (rest.charAt(0) == '[') {
            int close = rest.indexOf(']');
            return close < 0 ? null : rest.substring(1, close);
        }
        if (rest.charAt(0) != '.') {
            return null;
        }
        rest = rest.substring(1);
        int dot = rest.indexOf('.');
        return dot < 0 ? rest : rest.substring(0, dot);
    }

    /** 返回问题描述；合法返回 {@code null}。运行期也复用同一判断口径。 */
    static String validate(String sourceId, IngestionSourceRoutes.Route route) {
        if (!IngestionSourceRouteContract.isSourceId(sourceId)) {
            return "sourceId must match " + IngestionSourceRouteContract.SOURCE_ID.pattern();
        }
        if (route == null) {
            return "route must not be null";
        }
        if (!IngestionSourceRouteContract.isPipelineId(route.pipelineId())) {
            return "pipelineId must be a canonical UUID";
        }
        if (!IngestionSourceRouteContract.isPipelineVersion(route.pipelineVersion())) {
            return "pipelineVersion must match " + PIPELINE_VERSION.pattern();
        }
        if (!IngestionSourceRouteContract.isTaskType(route.taskType())) {
            return "taskType must match " + TASK_TYPE.pattern();
        }
        return null;
    }
}
