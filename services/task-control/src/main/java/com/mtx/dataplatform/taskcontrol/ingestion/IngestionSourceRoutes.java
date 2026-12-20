package com.mtx.dataplatform.taskcontrol.ingestion;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * 外部来源 → 不可变 Pipeline 版本 → taskType 的正式路由配置。
 *
 * <p>用途：把来源路由从「只能靠环境变量 + 重建容器」改为受支持的配置文件方式。
 * 推荐写在 {@code application-*.yml} 的 {@code task-control.ingestion.routes} 下，
 * 也可以用环境变量覆盖（例如 {@code TASKCONTROL_INGESTION_ROUTES_MYSOURCE_PIPELINEID}）。</p>
 *
 * <p>匹配规则（易误解行为）：</p>
 * <ol>
 *   <li>路由 key 是 {@code sourceId} 的<b>精确</b>匹配，大小写敏感，不做前缀或通配匹配。
 *       事件中的 sourceId 必须与配置 key 逐字相等。</li>
 *   <li>通过环境变量配置时，Spring 的 relaxed binding 会把 {@code .}、{@code -}、{@code :}
 *       当作分隔符或直接吞掉，因此含这些字符的 sourceId 无法可靠地用环境变量表达。
 *       这类 sourceId 必须写在 YAML 中。</li>
 *   <li>写在 YAML 里时，含 {@code .} 或 {@code :} 的 key 必须使用方括号转义
 *       （{@code "[e2e.payment]"}），否则 Spring 会把它们当成属性路径分隔符：含 {@code .}
 *       的路由会被<b>整条静默丢弃</b>，含 {@code :} 的 key 会被静默改写。转义方式与实测行为见
 *       {@code IngestionSourceRoutesBindingTest}。</li>
 *   <li>调用方不能通过事件正文指定 pipelineId / taskType；路由只能由服务端配置决定。</li>
 *   <li>路由值不做隐式规范化（不 trim、不改大小写）：配置错误应在启动期明确失败，
 *       而不是被静默修正成「看起来能跑」。</li>
 * </ol>
 *
 * <p>本类只做配置绑定，不访问数据库，也不决定业务语义；格式校验与「key 是否被静默丢弃/改写」
 * 的启动期检测见 {@link IngestionSourceRouteValidator}。</p>
 */
@ConfigurationProperties(prefix = "task-control.ingestion")
public class IngestionSourceRoutes {

    /**
     * 合法 sourceId 的唯一口径。
     *
     * <p>配置 key 与事件正文 {@code payload.sourceId} 必须同时满足本规则，否则两侧永远无法匹配。
     * 该常量被启动期校验（{@link IngestionSourceRouteValidator}）与运行期事件校验共同引用，
     * 避免「启动能过、运行被拒」或反之。规则本体定义在 {@link IngestionSourceRouteContract}，
     * 此处保留为公开别名，避免改动既有调用方与公开 API。</p>
     */
    public static final Pattern SOURCE_ID_PATTERN = IngestionSourceRouteContract.SOURCE_ID;

    private Map<String, Route> routes = new LinkedHashMap<>();

    public Map<String, Route> getRoutes() {
        return routes;
    }

    public void setRoutes(Map<String, Route> routes) {
        this.routes = routes == null ? new LinkedHashMap<>() : new LinkedHashMap<>(routes);
    }

    /**
     * 单条来源路由。
     *
     * @param pipelineId      已发布 Pipeline 的 UUID
     * @param pipelineVersion 形如 {@code v1} 的不可变版本
     * @param taskType        必须与某个已注册 WorkerExecutor 的 taskType 精确相等
     */
    public record Route(String pipelineId, String pipelineVersion, String taskType) {
    }
}
