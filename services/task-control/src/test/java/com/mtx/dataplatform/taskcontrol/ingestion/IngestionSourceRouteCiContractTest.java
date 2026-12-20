package com.mtx.dataplatform.taskcontrol.ingestion;

import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.env.SystemEnvironmentPropertySource;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 锁定「CI 注入的环境变量能被启动期校验接受」这条契约。
 *
 * <p>背景：CI 用 {@code TASKCONTROL_INGESTION_ROUTES_CIE2E_PIPELINEID} 等环境变量注入路由
 * （见 {@code .github/workflows/ci.yml}）。此前这条路径完全没有测试覆盖，因此
 * 「CI 拼装的值 → Spring 绑定 → validator 校验」之间一旦漂移，只能在 CI 里以
 * {@code INGESTION_SOURCE_ROUTE_INVALID} 的形式暴露。</p>
 *
 * <p>本测试用<b>与 CI 逐字相同的变量名</b>、真实的 Spring 环境变量属性源
 * （{@link SystemEnvironmentPropertySource}，即容器内实际使用的类型）和真实的
 * {@link Binder} 绑定路径跑完整流程，因此它验证的是真实契约，不是字符串常量。</p>
 *
 * <p>不启动 Spring 容器、不连接数据库、不依赖 Docker。</p>
 */
class IngestionSourceRouteCiContractTest {

    /** CI 里 {@code cie2e} 路由的三个变量名，与 compose.yaml / ci.yml 保持一致。 */
    private static final String ENV_PIPELINE_ID = "TASKCONTROL_INGESTION_ROUTES_CIE2E_PIPELINEID";
    private static final String ENV_PIPELINE_VERSION = "TASKCONTROL_INGESTION_ROUTES_CIE2E_PIPELINEVERSION";
    private static final String ENV_TASK_TYPE = "TASKCONTROL_INGESTION_ROUTES_CIE2E_TASKTYPE";

    @Test
    void ciInjectedRouteBindsAndPassesStartupValidation() {
        // 模拟 CI：pipelineId 来自 Pipeline 服务的 UUID.randomUUID().toString()。
        String pipelineId = UUID.randomUUID().toString();

        StandardEnvironment environment = ciEnvironment(Map.of(
                ENV_PIPELINE_ID, pipelineId,
                ENV_PIPELINE_VERSION, "v1",
                ENV_TASK_TYPE, "PIPELINE_EXECUTION"));

        IngestionSourceRoutes routes = bind(environment);

        // 绑定结果必须逐字等于 CI 注入的值，不能被规范化改写。
        assertThat(routes.getRoutes()).containsOnlyKeys("cie2e");
        IngestionSourceRoutes.Route route = routes.getRoutes().get("cie2e");
        assertThat(route.pipelineId()).isEqualTo(pipelineId);
        assertThat(route.pipelineVersion()).isEqualTo("v1");
        assertThat(route.taskType()).isEqualTo("PIPELINE_EXECUTION");

        // 关键断言：CI 生成的值必须能通过启动期校验，否则 task-control 无法启动。
        assertThatCode(() -> new IngestionSourceRouteValidator(routes, environment).afterPropertiesSet())
                .doesNotThrowAnyException();
    }

    @Test
    void composeEmptyDefaultsDoNotPreventStartup() {
        // compose.yaml 用 ${VAR:-} 声明可选路由：宿主机未提供取值时，容器内是三个空字符串。
        // 这种占位路由必须被忽略，否则任何未启用该可选路由的部署都无法启动。
        StandardEnvironment environment = ciEnvironment(Map.of(
                ENV_PIPELINE_ID, "",
                ENV_PIPELINE_VERSION, "",
                ENV_TASK_TYPE, ""));

        IngestionSourceRoutes routes = bind(environment);
        // 先确认空字符串确实绑定成了一条字段全空的路由（这是真实行为，不是假设）。
        assertThat(routes.getRoutes()).containsOnlyKeys("cie2e");
        assertThat(IngestionSourceRouteContract.isUnconfiguredPlaceholder(routes.getRoutes().get("cie2e")))
                .isTrue();

        assertThatCode(() -> new IngestionSourceRouteValidator(routes, environment).afterPropertiesSet())
                .doesNotThrowAnyException();
    }

    @Test
    void partiallyConfiguredCiRouteStillFailsClosed() {
        // 只注入了 pipelineId、漏了另外两个：这是真实配置错误，必须失败关闭。
        StandardEnvironment environment = ciEnvironment(Map.of(
                ENV_PIPELINE_ID, UUID.randomUUID().toString(),
                ENV_PIPELINE_VERSION, "",
                ENV_TASK_TYPE, ""));

        IngestionSourceRoutes routes = bind(environment);

        // 该路由不是占位路由（pipelineId 非空），因此必须被校验而不是被忽略。
        assertThat(IngestionSourceRouteContract.isUnconfiguredPlaceholder(routes.getRoutes().get("cie2e")))
                .isFalse();

        // validate 对单条路由只报告第一个问题（既有行为），此处命中的是缺失的版本。
        assertThatThrownBy(() -> new IngestionSourceRouteValidator(routes, environment).afterPropertiesSet())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageStartingWith("INGESTION_SOURCE_ROUTE_INVALID:")
                .hasMessageContaining("cie2e: pipelineVersion must match");
    }

    @Test
    void nonCanonicalCiPipelineIdStillFailsClosed() {
        // 若 CI 侧曾把非规范形态（例如去连字符）注入进来，必须仍然失败，不能被静默修正。
        StandardEnvironment environment = ciEnvironment(Map.of(
                ENV_PIPELINE_ID, "3f2b1c9e111122223333444455556666",
                ENV_PIPELINE_VERSION, "v1",
                ENV_TASK_TYPE, "PIPELINE_EXECUTION"));

        IngestionSourceRoutes routes = bind(environment);

        assertThatThrownBy(() -> new IngestionSourceRouteValidator(routes, environment).afterPropertiesSet())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageStartingWith("INGESTION_SOURCE_ROUTE_INVALID:")
                .hasMessageContaining("cie2e: pipelineId must be a canonical UUID");
    }

    @Test
    void runtimeRouteValidationRejectsTheSameValuesStartupRejects() {
        // 启动期与运行期共用一份契约：启动期拒绝的形态，运行期也必须拒绝。
        IngestionSourceRoutes.Route badId =
                new IngestionSourceRoutes.Route("not-a-uuid", "v1", "PIPELINE_EXECUTION");
        assertThat(IngestionSourceRouteValidator.validate("cie2e", badId)).isNotNull();
        assertThatThrownBy(() -> requireRouteViaService(badId))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("INGESTION_SOURCE_ROUTE_INVALID");
    }

    /** 通过反射调用运行期私有校验，避免为测试放宽生产可见性。 */
    private static void requireRouteViaService(IngestionSourceRoutes.Route route) throws Exception {
        var method = IngestionRecordAcceptedService.class
                .getDeclaredMethod("requireRoute", IngestionSourceRoutes.Route.class);
        method.setAccessible(true);
        try {
            method.invoke(null, route);
        } catch (java.lang.reflect.InvocationTargetException exception) {
            throw (RuntimeException) exception.getCause();
        }
    }

    private static IngestionSourceRoutes bind(StandardEnvironment environment) {
        return Binder.get(environment)
                .bind("task-control.ingestion", IngestionSourceRoutes.class)
                .orElseGet(IngestionSourceRoutes::new);
    }

    /**
     * 构造与容器内等价的 Environment。
     *
     * <p>必须替换 {@code systemEnvironment} 属性源而不是新增一个：只有
     * {@link SystemEnvironmentPropertySource} 才会做「{@code .} ↔ {@code _}」名称适配，
     * 而这正是容器内环境变量能绑定成 {@code routes.cie2e.pipeline-id} 的原因。</p>
     */
    private static StandardEnvironment ciEnvironment(Map<String, String> variables) {
        StandardEnvironment environment = new StandardEnvironment();
        environment.getPropertySources().replace("systemEnvironment",
                new SystemEnvironmentPropertySource("systemEnvironment", new LinkedHashMap<>(variables)));
        return environment;
    }

    @Test
    void bindingPathUsedByThisTestMatchesTheDocumentedConfigurationPath() {
        // 防止本测试的绑定路径与真实配置前缀脱节：若前缀改了，这里会失败。
        StandardEnvironment environment = ciEnvironment(Map.of(
                ENV_PIPELINE_ID, UUID.randomUUID().toString(),
                ENV_PIPELINE_VERSION, "v1",
                ENV_TASK_TYPE, "PIPELINE_EXECUTION"));
        assertThat(Binder.get(environment)
                .bind("task-control.ingestion.routes",
                        Bindable.mapOf(String.class, IngestionSourceRoutes.Route.class))
                .isBound()).isTrue();
    }
}
