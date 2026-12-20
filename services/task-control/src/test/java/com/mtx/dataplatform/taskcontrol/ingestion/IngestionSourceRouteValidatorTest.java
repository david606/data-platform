package com.mtx.dataplatform.taskcontrol.ingestion;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 验证来源路由在启动期的校验行为。
 *
 * <p>不启动 Spring、不连接数据库：只验证配置错误会在启动阶段明确失败，
 * 而不是留到第一条外部事件到达时才暴露。</p>
 */
class IngestionSourceRouteValidatorTest {

    private static final String PIPELINE_ID = UUID.randomUUID().toString();

    @Test
    void shouldAcceptEmptyRoutesBecauseNotEveryDeploymentReceivesExternalEvents() {
        IngestionSourceRoutes routes = new IngestionSourceRoutes();
        routes.setRoutes(Map.of());

        assertThatCode(() -> new IngestionSourceRouteValidator(routes).afterPropertiesSet())
                .doesNotThrowAnyException();
    }

    @Test
    void shouldAcceptAValidRoute() {
        IngestionSourceRoutes routes = routes("meituan-waimai",
                new IngestionSourceRoutes.Route(PIPELINE_ID, "v1", "PIPELINE_EXECUTION"));

        assertThatCode(() -> new IngestionSourceRouteValidator(routes).afterPropertiesSet())
                .doesNotThrowAnyException();
    }

    @Test
    void shouldRejectNonUuidPipelineId() {
        IngestionSourceRoutes routes = routes("pos",
                new IngestionSourceRoutes.Route("not-a-uuid", "v1", "PIPELINE_EXECUTION"));

        assertThatThrownBy(() -> new IngestionSourceRouteValidator(routes).afterPropertiesSet())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageStartingWith("INGESTION_SOURCE_ROUTE_INVALID:")
                .hasMessageContaining("pos: pipelineId must be a canonical UUID");
    }

    @Test
    void shouldRejectMalformedPipelineVersion() {
        IngestionSourceRoutes routes = routes("pos",
                new IngestionSourceRoutes.Route(PIPELINE_ID, "1", "PIPELINE_EXECUTION"));

        assertThatThrownBy(() -> new IngestionSourceRouteValidator(routes).afterPropertiesSet())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("pipelineVersion must match v[1-9][0-9]{0,18}");
    }

    @Test
    void shouldRejectIllegalTaskType() {
        IngestionSourceRoutes routes = routes("pos",
                new IngestionSourceRoutes.Route(PIPELINE_ID, "v1", "bad task type!"));

        assertThatThrownBy(() -> new IngestionSourceRouteValidator(routes).afterPropertiesSet())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("taskType must match");
    }

    @Test
    void shouldReportEveryInvalidRouteInOneMessage() {
        Map<String, IngestionSourceRoutes.Route> configured = new LinkedHashMap<>();
        configured.put("first", new IngestionSourceRoutes.Route("bad", "v1", "PIPELINE_EXECUTION"));
        configured.put("second", new IngestionSourceRoutes.Route(PIPELINE_ID, "x", "PIPELINE_EXECUTION"));
        IngestionSourceRoutes routes = new IngestionSourceRoutes();
        routes.setRoutes(configured);

        assertThatThrownBy(() -> new IngestionSourceRouteValidator(routes).afterPropertiesSet())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("first:")
                .hasMessageContaining("second:");
    }

    @Test
    void shouldNotNormalizeRouteValuesSoConfigurationErrorsStayVisible() {
        IngestionSourceRoutes.Route route = new IngestionSourceRoutes.Route(
                " " + PIPELINE_ID + " ", " v1 ", " pipeline_execution ");

        assertThat(route.pipelineId()).isEqualTo(" " + PIPELINE_ID + " ");
        assertThat(IngestionSourceRouteValidator.validate("pos", route))
                .isEqualTo("pipelineId must be a canonical UUID");
    }

    @Test
    void shouldAcceptSourceIdsContainingDotAndColon() {
        // 含 "." 与 ":" 的 sourceId 是合法的：不应通过禁止这些字符来回避绑定问题。
        IngestionSourceRoutes.Route route =
                new IngestionSourceRoutes.Route(PIPELINE_ID, "v1", "PAYMENT_OBSERVATION");

        assertThat(IngestionSourceRouteValidator.validate("e2e.payment", route)).isNull();
        assertThat(IngestionSourceRouteValidator.validate("e2e:payment", route)).isNull();
        assertThat(IngestionSourceRouteValidator.validate("meituan-waimai", route)).isNull();
        assertThat(IngestionSourceRouteValidator.validate("e2e_payment_1", route)).isNull();
    }

    @Test
    void shouldRejectSourceIdThatCannotMatchAnyIngestedEvent() {
        // 配置 key 必须满足与事件正文相同的规则，否则运行期永远查不到路由。
        IngestionSourceRoutes.Route route =
                new IngestionSourceRoutes.Route(PIPELINE_ID, "v1", "PIPELINE_EXECUTION");

        assertThat(IngestionSourceRouteValidator.validate("e2e payment", route))
                .isEqualTo("sourceId must match " + IngestionSourceRoutes.SOURCE_ID_PATTERN.pattern());
        assertThat(IngestionSourceRouteValidator.validate("-leading", route))
                .startsWith("sourceId must match");
        assertThat(IngestionSourceRouteValidator.validate("x".repeat(129), route))
                .startsWith("sourceId must match");
    }

    @Test
    void shouldApplyTheSameSourceIdRuleAsTheRuntimeEventValidation() {
        // 运行期事件校验引用同一常量，因此这里断言常量本身即可保证两侧口径一致。
        assertThat(IngestionSourceRoutes.SOURCE_ID_PATTERN.pattern())
                .isEqualTo("[A-Za-z0-9][A-Za-z0-9._:-]{0,127}");
        assertThat(IngestionSourceRoutes.SOURCE_ID_PATTERN.matcher("e2e.payment").matches()).isTrue();
        assertThat(IngestionSourceRoutes.SOURCE_ID_PATTERN.matcher("e2e:payment").matches()).isTrue();
        assertThat(IngestionSourceRoutes.SOURCE_ID_PATTERN.matcher("e2e payment").matches()).isFalse();
    }

    private static IngestionSourceRoutes routes(String sourceId, IngestionSourceRoutes.Route route) {
        IngestionSourceRoutes routes = new IngestionSourceRoutes();
        routes.setRoutes(Map.of(sourceId, route));
        return routes;
    }
}
