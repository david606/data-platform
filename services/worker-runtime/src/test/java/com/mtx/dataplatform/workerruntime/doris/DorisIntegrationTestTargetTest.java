package com.mtx.dataplatform.workerruntime.doris;

import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * {@link DorisIntegrationTestTarget} 的配置与安全校验测试。
 *
 * <p>本类<b>不连接任何数据库</b>：只验证环境变量解析与库名安全校验。
 * 门控未开启、配置缺失、库名不合规三种情况都必须在使用任何连接之前失败。</p>
 */
class DorisIntegrationTestTargetTest {

    private static final String DEV_DORIS_URL = "jdbc:mysql://192.168.1.50:9030/data_platform_poc";

    private static Map<String, String> enabled() {
        Map<String, String> environment = new HashMap<>();
        environment.put(DorisIntegrationTestTarget.ENABLED_VARIABLE, "true");
        environment.put(DorisIntegrationTestTarget.URL_VARIABLE, DEV_DORIS_URL);
        environment.put(DorisIntegrationTestTarget.USERNAME_VARIABLE, "root");
        environment.put(DorisIntegrationTestTarget.PASSWORD_VARIABLE, "");
        return environment;
    }

    @Test
    void acceptsDevDorisAddress() {
        DorisIntegrationTestTarget target = DorisIntegrationTestTarget.fromEnvironment(enabled());

        assertThat(target.jdbcUrl()).isEqualTo(DEV_DORIS_URL);
        assertThat(target.username()).isEqualTo("root");
    }

    @Test
    void acceptsAnyHostAsLongAsTheDatabaseIsThePocDatabase() {
        // 关键回归：地址不再被写死为 192.168.0.198，dev Doris 与未来的隔离实例都可使用。
        Map<String, String> environment = enabled();
        environment.put(DorisIntegrationTestTarget.URL_VARIABLE,
                "jdbc:mysql://10.0.0.7:9030/data_platform_poc?useSSL=false");

        assertThat(DorisIntegrationTestTarget.fromEnvironment(environment).database())
                .isEqualTo("data_platform_poc");
    }

    @Test
    void reportsThePocDatabaseWhenTheNameIsCorrect() {
        assertThat(DorisIntegrationTestTarget.fromEnvironment(enabled()).database())
                .isEqualTo(DorisJdbcUrls.POC_DATABASE);
    }

    @Test
    void rejectsAnotherDatabaseBeforeConnecting() {
        Map<String, String> environment = enabled();
        environment.put(DorisIntegrationTestTarget.URL_VARIABLE,
                "jdbc:mysql://192.168.1.50:9030/some_other_database");

        assertThatThrownBy(() -> DorisIntegrationTestTarget.fromEnvironment(environment))
                .isInstanceOf(DorisIntegrationTestConfigurationException.class)
                .hasMessageContaining("data_platform_poc");
    }

    @Test
    void rejectsCredentialsEmbeddedInTheUrl() {
        Map<String, String> environment = enabled();
        environment.put(DorisIntegrationTestTarget.URL_VARIABLE,
                "jdbc:mysql://root:secret@192.168.1.50:9030/data_platform_poc");

        assertThatThrownBy(() -> DorisIntegrationTestTarget.fromEnvironment(environment))
                .isInstanceOf(DorisIntegrationTestConfigurationException.class);
    }

    @Test
    void rejectsNonMysqlProtocolAndMissingDatabaseName() {
        Map<String, String> environment = enabled();

        environment.put(DorisIntegrationTestTarget.URL_VARIABLE,
                "jdbc:doris://192.168.1.50:9030/data_platform_poc");
        assertThatThrownBy(() -> DorisIntegrationTestTarget.fromEnvironment(environment))
                .isInstanceOf(DorisIntegrationTestConfigurationException.class);

        environment.put(DorisIntegrationTestTarget.URL_VARIABLE, "jdbc:mysql://192.168.1.50:9030");
        assertThatThrownBy(() -> DorisIntegrationTestTarget.fromEnvironment(environment))
                .isInstanceOf(DorisIntegrationTestConfigurationException.class);
    }

    @Test
    void doesNotResolveAnythingWhenTheGateIsOff() {
        // 未开启门控时必须静默不启用，绝不能因本机其它环境变量缺失或非法而报错。
        assertThat(DorisIntegrationTestTarget.gateEnabled(Map.of())).isFalse();
        assertThat(DorisIntegrationTestTarget.gateEnabled(
                Map.of(DorisIntegrationTestTarget.ENABLED_VARIABLE, "false"))).isFalse();
        assertThat(DorisIntegrationTestTarget.gateEnabled(
                Map.of(DorisIntegrationTestTarget.ENABLED_VARIABLE, "TRUE"))).isFalse();
    }

    @Test
    void refusesToResolveWhenTheGateIsOffEvenWithAValidUrl() {
        Map<String, String> environment = enabled();
        environment.put(DorisIntegrationTestTarget.ENABLED_VARIABLE, "false");

        assertThatThrownBy(() -> DorisIntegrationTestTarget.fromEnvironment(environment))
                .isInstanceOf(DorisIntegrationTestConfigurationException.class)
                .hasMessageContaining(DorisIntegrationTestTarget.ENABLED_VARIABLE);
    }

    @Test
    void failsClearlyWhenRequiredConfigurationIsMissing() {
        Map<String, String> withoutUrl = enabled();
        withoutUrl.remove(DorisIntegrationTestTarget.URL_VARIABLE);
        assertThatThrownBy(() -> DorisIntegrationTestTarget.fromEnvironment(withoutUrl))
                .isInstanceOf(DorisIntegrationTestConfigurationException.class)
                .hasMessageContaining(DorisIntegrationTestTarget.URL_VARIABLE);

        Map<String, String> blankUrl = enabled();
        blankUrl.put(DorisIntegrationTestTarget.URL_VARIABLE, "   ");
        assertThatThrownBy(() -> DorisIntegrationTestTarget.fromEnvironment(blankUrl))
                .isInstanceOf(DorisIntegrationTestConfigurationException.class)
                .hasMessageContaining(DorisIntegrationTestTarget.URL_VARIABLE);

        Map<String, String> withoutUsername = enabled();
        withoutUsername.remove(DorisIntegrationTestTarget.USERNAME_VARIABLE);
        assertThatThrownBy(() -> DorisIntegrationTestTarget.fromEnvironment(withoutUsername))
                .isInstanceOf(DorisIntegrationTestConfigurationException.class)
                .hasMessageContaining(DorisIntegrationTestTarget.USERNAME_VARIABLE);
    }

    @Test
    void treatsAnAbsentPasswordAsEmptyInsteadOfFailing() {
        // dev Doris 的 root 为空密码，因此密码缺失是合法配置，不能当成错误。
        Map<String, String> environment = enabled();
        environment.remove(DorisIntegrationTestTarget.PASSWORD_VARIABLE);

        assertThat(DorisIntegrationTestTarget.fromEnvironment(environment).password()).isEmpty();
    }
}
