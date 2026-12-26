package com.mtx.dataplatform.platformmanagement.publication.manifest;

import com.mtx.dataplatform.platformmanagement.doris.DorisDataSourceConfiguration;
import com.mtx.dataplatform.platformmanagement.publication.manifest.meituan.AdsMeituanOrderDailyMetricVerificationPlugin;
import com.mtx.dataplatform.platformmanagement.publication.manifest.meituan.DimMeituanOrderStatusVerificationPlugin;
import com.mtx.dataplatform.platformmanagement.publication.manifest.meituan.DwdMeituanOrderVerificationPlugin;
import com.mtx.dataplatform.platformmanagement.publication.manifest.meituan.DwsMeituanOrderStatusDailyVerificationPlugin;
import com.mtx.dataplatform.platformmanagement.publication.manifest.meituan.OdsMeituanOrderVerificationPlugin;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.boot.jdbc.autoconfigure.JdbcTemplateAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;

import javax.sql.DataSource;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 按表核验插件的数据源绑定测试。
 *
 * <p><b>为什么必须存在</b>：Platform Management 同时存在两个 {@link DataSource}——
 * {@code dataSource}（MySQL 元数据库，{@code @Primary}）与 {@code dorisDataSource}（物理数据核验）。
 * Spring Boot 的 {@code JdbcTemplateAutoConfiguration} 带 {@code @ConditionalOnSingleCandidate}，
 * 但仍会为 {@code @Primary} 的 MySQL 创建唯一的 {@code jdbcTemplate} Bean。
 * 因此插件构造函数若只写 {@code JdbcTemplate} 而不加 {@code @Qualifier("dorisDataSource")}，
 * 注入到的是 <b>MySQL 元数据库</b>，导致所有 {@code DESC}/{@code SELECT} 因
 * {@code Unknown database 'data_platform_poc'} 失败，核验被降级为 {@code INDETERMINATE}。</p>
 *
 * <p><b>本测试不连接任何数据库</b>：两个连接池都用 {@code initialization-fail-timeout=-1}
 * 延迟建连，测试只核对 Bean 身份与注入绑定，不发出 SQL。</p>
 *
 * <p><b>可证伪性</b>：去掉任一插件构造函数上的 {@code @Qualifier} 后，
 * 对应断言会因「插件持有 MySQL 元数据库连接」而失败。</p>
 */
class DorisVerificationPluginDataSourceTest {

    private static final String POC_URL = "jdbc:mysql://192.168.0.198:9030/data_platform_poc";
    private static final String METADATA_MARKER = "platform_management_marker";

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(
                    DataSourceAutoConfiguration.class,
                    JdbcTemplateAutoConfiguration.class))
            .withUserConfiguration(
                    DorisDataSourceConfiguration.class,
                    OdsOrderPocVerificationPlugin.class,
                    OdsPaymentPocVerificationPlugin.class,
                    OdsMeituanOrderVerificationPlugin.class,
                    DwdMeituanOrderVerificationPlugin.class,
                    DimMeituanOrderStatusVerificationPlugin.class,
                    DwsMeituanOrderStatusDailyVerificationPlugin.class,
                    AdsMeituanOrderDailyMetricVerificationPlugin.class)
            .withPropertyValues(
                    "spring.datasource.url=jdbc:mysql://127.0.0.1:3306/" + METADATA_MARKER,
                    "spring.datasource.username=platform_management_app",
                    "spring.datasource.password=metadata-secret",
                    "spring.datasource.hikari.initialization-fail-timeout=-1",
                    "spring.datasource.hikari.connection-timeout=500",
                    "platform.doris.enabled=true",
                    "platform.doris.datasource.url=" + POC_URL,
                    "platform.doris.datasource.username=root",
                    "platform.doris.datasource.password=");

    /** 每个按表核验插件都必须绑定 Doris 数据源，而不是 MySQL 元数据库。 */
    @Test
    void everyDorisVerificationPluginIsWiredToTheDorisDataSource() {
        runner.run(context -> {
            assertThat(context).hasNotFailed();
            DataSource doris = context.getBean("dorisDataSource", DataSource.class);
            DataSource metadata = context.getBean("dataSource", DataSource.class);
            // 前置：两个数据源必须可区分，否则本测试会无意义地通过。
            assertThat(doris).isNotSameAs(metadata);

            Map<String, PhysicalOutputVerifierPlugin> plugins = new LinkedHashMap<>();
            plugins.put("ods_order_poc", context.getBean(OdsOrderPocVerificationPlugin.class));
            plugins.put("ods_payment_poc", context.getBean(OdsPaymentPocVerificationPlugin.class));
            plugins.put("ods_meituan_order", context.getBean(OdsMeituanOrderVerificationPlugin.class));
            plugins.put("dwd_meituan_order", context.getBean(DwdMeituanOrderVerificationPlugin.class));
            plugins.put("dim_meituan_order_status",
                    context.getBean(DimMeituanOrderStatusVerificationPlugin.class));
            plugins.put("dws_meituan_order_status_daily",
                    context.getBean(DwsMeituanOrderStatusDailyVerificationPlugin.class));
            plugins.put("ads_meituan_order_daily_metric",
                    context.getBean(AdsMeituanOrderDailyMetricVerificationPlugin.class));

            for (Map.Entry<String, PhysicalOutputVerifierPlugin> entry : plugins.entrySet()) {
                JdbcTemplate injected = (JdbcTemplate) ReflectionTestUtils.getField(
                        entry.getValue(), "jdbcTemplate");
                assertThat(injected)
                        .as("plugin %s must hold a JdbcTemplate", entry.getKey())
                        .isNotNull();
                assertThat(injected.getDataSource())
                        .as("plugin %s must use dorisDataSource, not the MySQL metadata source",
                                entry.getKey())
                        .isSameAs(doris)
                        .isNotSameAs(metadata);
            }
        });
    }

    /**
     * 反向锚点：无 {@code @Qualifier} 的 {@code JdbcTemplate} 注入确实是 MySQL 元数据库。
     *
     * <p>这条断言把「缺陷为什么存在」固化为可执行事实。若未来 Spring Boot 改变
     * 多数据源下的 {@code JdbcTemplate} 自动装配行为，本测试会失败，提醒重新评估本修复的必要性。</p>
     */
    @Test
    void unqualifiedJdbcTemplateResolvesToTheMysqlMetadataSource() {
        runner.run(context -> {
            DataSource doris = context.getBean("dorisDataSource", DataSource.class);
            JdbcTemplate unqualified = context.getBean(JdbcTemplate.class);

            assertThat(unqualified.getDataSource())
                    .isSameAs(context.getBean("dataSource", DataSource.class))
                    .isNotSameAs(doris);
        });
    }
}
