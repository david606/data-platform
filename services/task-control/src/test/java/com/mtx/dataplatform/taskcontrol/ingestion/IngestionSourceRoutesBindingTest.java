package com.mtx.dataplatform.taskcontrol.ingestion;

import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.io.ByteArrayResource;

import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 验证 {@code task-control.ingestion.routes} 的 YAML Map key 绑定行为。
 *
 * <p>这些用例锁定 Spring Boot 的真实行为，而不是文档里的假设：Map 的 key 被当成属性路径，
 * 因此含 {@code .} 或 {@code :} 的 sourceId 必须用方括号转义。若未来升级 Spring Boot 后
 * 行为变化，本测试会直接失败，而不是让线上路由「悄悄不存在」。</p>
 *
 * <p>全部为纯内存测试：只解析 YAML 并做配置绑定，不启动容器、不连接数据库。</p>
 */
class IngestionSourceRoutesBindingTest {

    private static final String PIPELINE_ID = "3f2b1c9e-1111-2222-3333-444455556666";

    @Test
    void bindsPlainKeyAsIs() {
        IngestionSourceRoutes routes = bind("""
                task-control:
                  ingestion:
                    routes:
                      e2e-order:
                        pipeline-id: %s
                        pipeline-version: v1
                        task-type: PIPELINE_EXECUTION
                """.formatted(PIPELINE_ID));

        assertThat(routes.getRoutes()).containsOnlyKeys("e2e-order");
        assertThat(routes.getRoutes().get("e2e-order"))
                .isEqualTo(new IngestionSourceRoutes.Route(PIPELINE_ID, "v1", "PIPELINE_EXECUTION"));
    }

    @Test
    void bindsDottedKeyOnlyWhenEscapedWithBrackets() {
        IngestionSourceRoutes escaped = bind("""
                task-control:
                  ingestion:
                    routes:
                      "[e2e.payment]":
                        pipeline-id: %s
                        pipeline-version: v1
                        task-type: PAYMENT_OBSERVATION
                """.formatted(PIPELINE_ID));

        // 方括号转义后，绑定出的 key 与配置原文逐字相等。
        assertThat(escaped.getRoutes()).containsOnlyKeys("e2e.payment");
        assertThat(escaped.getRoutes().get("e2e.payment"))
                .isEqualTo(new IngestionSourceRoutes.Route(PIPELINE_ID, "v1", "PAYMENT_OBSERVATION"));

        // 未转义时 Spring 把 "." 当成属性路径分隔符，整条路由被静默丢弃。
        IngestionSourceRoutes unescaped = bind("""
                task-control:
                  ingestion:
                    routes:
                      e2e.payment:
                        pipeline-id: %s
                        pipeline-version: v1
                        task-type: PAYMENT_OBSERVATION
                """.formatted(PIPELINE_ID));

        assertThat(unescaped.getRoutes()).isEmpty();
    }

    @Test
    void bindsColonKeyOnlyWhenEscapedWithBrackets() {
        IngestionSourceRoutes escaped = bind("""
                task-control:
                  ingestion:
                    routes:
                      "[e2e:payment]":
                        pipeline-id: %s
                        pipeline-version: v1
                        task-type: PAYMENT_OBSERVATION
                """.formatted(PIPELINE_ID));

        assertThat(escaped.getRoutes()).containsOnlyKeys("e2e:payment");
        assertThat(escaped.getRoutes().get("e2e:payment"))
                .isEqualTo(new IngestionSourceRoutes.Route(PIPELINE_ID, "v1", "PAYMENT_OBSERVATION"));

        // 未转义时 ":" 会被吞掉：key 被静默改写成 e2epayment，与来源侧永远匹配不上。
        IngestionSourceRoutes unescaped = bind("""
                task-control:
                  ingestion:
                    routes:
                      "e2e:payment":
                        pipeline-id: %s
                        pipeline-version: v1
                        task-type: PAYMENT_OBSERVATION
                """.formatted(PIPELINE_ID));

        assertThat(unescaped.getRoutes()).containsOnlyKeys("e2epayment");
        assertThat(unescaped.getRoutes()).doesNotContainKey("e2e:payment");
    }

    @Test
    void bindsEverySourceIdShapeInOneDocument() {
        IngestionSourceRoutes routes = bind("""
                task-control:
                  ingestion:
                    routes:
                      e2e-order:
                        pipeline-id: %s
                        pipeline-version: v1
                        task-type: PIPELINE_EXECUTION
                      "[e2e.payment]":
                        pipeline-id: %s
                        pipeline-version: v1
                        task-type: PAYMENT_OBSERVATION
                      "[e2e:refund]":
                        pipeline-id: %s
                        pipeline-version: v2
                        task-type: PAYMENT_OBSERVATION
                """.formatted(PIPELINE_ID, PIPELINE_ID, PIPELINE_ID));

        // 三种形态共存，绑定结果与配置原文逐字一致。
        assertThat(routes.getRoutes().keySet())
                .containsExactlyInAnyOrder("e2e-order", "e2e.payment", "e2e:refund");
        assertThat(routes.getRoutes().get("e2e:refund").pipelineVersion()).isEqualTo("v2");
    }

    @Test
    void escapedKeysStillSatisfyTheSharedSourceIdPattern() {
        IngestionSourceRoutes routes = bind("""
                task-control:
                  ingestion:
                    routes:
                      "[e2e.payment]":
                        pipeline-id: %s
                        pipeline-version: v1
                        task-type: PAYMENT_OBSERVATION
                """.formatted(PIPELINE_ID));

        // 含 "." 与 ":" 的 sourceId 是合法的，不应被禁止；只需在 YAML 中转义。
        assertThat(routes.getRoutes().keySet())
                .allSatisfy(sourceId -> assertThat(sourceId)
                        .matches(IngestionSourceRoutes.SOURCE_ID_PATTERN));
        assertThat(IngestionSourceRouteValidator.validate(
                "e2e.payment", routes.getRoutes().get("e2e.payment"))).isNull();
        assertThat(IngestionSourceRouteValidator.validate(
                "e2e:payment", new IngestionSourceRoutes.Route(PIPELINE_ID, "v1", "PAYMENT_OBSERVATION")))
                .isNull();
    }

    @Test
    void startupValidatorRejectsDottedKeyThatSpringSilentlyDropped() {
        // 配置源里有 e2e.payment，但绑定结果为空：这正是「静默丢弃」，必须在启动期失败。
        assertThatThrownBy(() -> new IngestionSourceRouteValidator(new IngestionSourceRoutes(), environment("""
                task-control:
                  ingestion:
                    routes:
                      e2e.payment:
                        pipeline-id: %s
                        pipeline-version: v1
                        task-type: PAYMENT_OBSERVATION
                """.formatted(PIPELINE_ID))).afterPropertiesSet())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageStartingWith("INGESTION_SOURCE_ROUTE_KEY_MISBOUND:")
                .hasMessageContaining("e2e")
                .hasMessageContaining("[e2e.payment]");
    }

    @Test
    void startupValidatorRejectsColonKeyThatSpringSilentlyRewrote() {
        // 配置源里是 e2e:payment，绑定结果却是 e2epayment：必须在启动期失败，而不是运行期才暴露。
        assertThatThrownBy(() -> new IngestionSourceRouteValidator(new IngestionSourceRoutes(), environment("""
                task-control:
                  ingestion:
                    routes:
                      "e2e:payment":
                        pipeline-id: %s
                        pipeline-version: v1
                        task-type: PAYMENT_OBSERVATION
                """.formatted(PIPELINE_ID))).afterPropertiesSet())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageStartingWith("INGESTION_SOURCE_ROUTE_KEY_MISBOUND:")
                .hasMessageContaining("e2e:payment");
    }

    @Test
    void startupValidatorAcceptsEscapedKeys() {
        StandardEnvironment environment = environment("""
                task-control:
                  ingestion:
                    routes:
                      e2e-order:
                        pipeline-id: %s
                        pipeline-version: v1
                        task-type: PIPELINE_EXECUTION
                      "[e2e.payment]":
                        pipeline-id: %s
                        pipeline-version: v1
                        task-type: PAYMENT_OBSERVATION
                      "[e2e:refund]":
                        pipeline-id: %s
                        pipeline-version: v2
                        task-type: PAYMENT_OBSERVATION
                """.formatted(PIPELINE_ID, PIPELINE_ID, PIPELINE_ID));
        IngestionSourceRoutes routes = Binder.get(environment)
                .bind("task-control.ingestion", IngestionSourceRoutes.class)
                .orElseGet(IngestionSourceRoutes::new);

        new IngestionSourceRouteValidator(routes, environment).afterPropertiesSet();

        assertThat(routes.getRoutes().keySet())
                .containsExactlyInAnyOrder("e2e-order", "e2e.payment", "e2e:refund");
    }

    @Test
    void rawSourceIdOfRestoresEscapedAndUnescapedForms() {
        assertThat(IngestionSourceRouteValidator.rawSourceIdOf(
                "task-control.ingestion.routes.e2e-order.pipeline-id")).isEqualTo("e2e-order");
        // 未转义的点被当成路径分隔符，只能还原出第一段——这正是检测依据。
        assertThat(IngestionSourceRouteValidator.rawSourceIdOf(
                "task-control.ingestion.routes.e2e.payment.pipeline-id")).isEqualTo("e2e");
        assertThat(IngestionSourceRouteValidator.rawSourceIdOf(
                "task-control.ingestion.routes[e2e.payment].pipeline-id")).isEqualTo("e2e.payment");
        assertThat(IngestionSourceRouteValidator.rawSourceIdOf(
                "task-control.ingestion.routes[e2e:refund].task-type")).isEqualTo("e2e:refund");
        assertThat(IngestionSourceRouteValidator.rawSourceIdOf("task-control.ingestion.routes")).isNull();
        assertThat(IngestionSourceRouteValidator.rawSourceIdOf("server.port")).isNull();
        assertThat(IngestionSourceRouteValidator.rawSourceIdOf(null)).isNull();
    }

    private static IngestionSourceRoutes bind(String yaml) {
        StandardEnvironment environment = environment(yaml);
        return Binder.get(environment)
                .bind("task-control.ingestion", IngestionSourceRoutes.class)
                .orElseGet(IngestionSourceRoutes::new);
    }

    private static StandardEnvironment environment(String yaml) {
        try {
            List<org.springframework.core.env.PropertySource<?>> sources = new YamlPropertySourceLoader()
                    .load("test-yaml", new ByteArrayResource(yaml.getBytes(StandardCharsets.UTF_8)));
            StandardEnvironment environment = new StandardEnvironment();
            sources.forEach(environment.getPropertySources()::addFirst);
            return environment;
        } catch (java.io.IOException exception) {
            throw new IllegalStateException("测试 YAML 无法解析", exception);
        }
    }
}
