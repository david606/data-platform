package com.mtx.dataplatform.platformmanagement.publication.manifest;

import com.mtx.dataplatform.contracts.example.DimMeituanOrderStatusRow;
import com.mtx.dataplatform.contracts.example.DwdMeituanOrderRow;
import com.mtx.dataplatform.contracts.example.DwsMeituanOrderStatusDailyRow;
import com.mtx.dataplatform.contracts.example.OdsMeituanOrderRow;
import com.mtx.dataplatform.contracts.poc.OdsOrderPocRow;
import com.mtx.dataplatform.contracts.poc.OdsPaymentPocRow;
import com.mtx.dataplatform.platformmanagement.publication.manifest.meituan.DimMeituanOrderStatusVerificationPlugin;
import com.mtx.dataplatform.platformmanagement.publication.manifest.meituan.DwdMeituanOrderVerificationPlugin;
import com.mtx.dataplatform.platformmanagement.publication.manifest.meituan.DwsMeituanOrderStatusDailyVerificationPlugin;
import com.mtx.dataplatform.platformmanagement.publication.manifest.meituan.OdsMeituanOrderVerificationPlugin;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

/**
 * I-2 抽取后新增的注册表不变式测试。
 *
 * <p>这些测试覆盖抽取前无法自动断言、只能靠人工对照的两件事：
 * ① 重复注册同一张表必须让启动失败；② 定位符白名单必须由插件注册表派生，
 * 不能与插件清单不同步。抽取前这两处是两份手写清单，新增表时漏改一处会静默失效。</p>
 */
class PhysicalOutputVerifierPluginRegistryTest {

    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);

    @Test
    void registryIndexesEveryPluginByItsTable() {
        List<PhysicalOutputVerifierPlugin> plugins = allPlugins();

        PhysicalOutputVerifierPluginRegistry registry = new PhysicalOutputVerifierPluginRegistry(plugins);

        assertThat(registry.tables()).hasSize(plugins.size());
        for (PhysicalOutputVerifierPlugin plugin : plugins) {
            assertThat(registry.resolve(plugin.table())).isSameAs(plugin);
        }
    }

    @Test
    void unknownTableResolvesToNullSoCallerCanFallBack() {
        PhysicalOutputVerifierPluginRegistry registry =
                new PhysicalOutputVerifierPluginRegistry(allPlugins());

        assertThat(registry.resolve("table_not_registered")).isNull();
        assertThat(registry.resolve(null)).isNull();
    }

    @Test
    void duplicateTableRegistrationFailsFastInsteadOfPickingOne() {
        PhysicalOutputVerifierPlugin first = new OdsOrderPocVerificationPlugin(jdbc);
        PhysicalOutputVerifierPlugin second = new OdsOrderPocVerificationPlugin(jdbc);

        assertThatThrownBy(() -> new PhysicalOutputVerifierPluginRegistry(List.of(first, second)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("DUPLICATE_PHYSICAL_OUTPUT_VERIFIER_PLUGIN_TABLE:ods_order_poc")
                .hasMessageContaining(OdsOrderPocVerificationPlugin.class.getName());
    }

    @Test
    void blankOrNullTableIsRejected() {
        PhysicalOutputVerifierPlugin blank = plugin("", "blank");
        PhysicalOutputVerifierPlugin missing = plugin(null, "missing");

        assertThatThrownBy(() -> new PhysicalOutputVerifierPluginRegistry(List.of(blank)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("INVALID_PHYSICAL_OUTPUT_VERIFIER_PLUGIN_TABLE");
        assertThatThrownBy(() -> new PhysicalOutputVerifierPluginRegistry(List.of(missing)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("INVALID_PHYSICAL_OUTPUT_VERIFIER_PLUGIN_TABLE");
    }

    @Test
    void nullPluginIsRejected() {
        assertThatThrownBy(() -> new PhysicalOutputVerifierPluginRegistry(
                java.util.Arrays.asList(new OdsOrderPocVerificationPlugin(jdbc), null)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("NULL_PHYSICAL_OUTPUT_VERIFIER_PLUGIN");
    }

    @Test
    void emptyPluginSetIsAllowedSoThePortRemainsUsableWithoutBusinessTables() {
        PhysicalOutputVerifierPluginRegistry registry =
                new PhysicalOutputVerifierPluginRegistry(List.of());

        assertThat(registry.tables()).isEmpty();
        assertThat(registry.resolve("poc_events")).isNull();
    }

    /**
     * 白名单必须由注册表派生：抽取前 {@code ALLOWED_TABLES} 与 if/else 分支是两份手写清单。
     */
    @Test
    void locatorWhitelistIsDerivedFromRegisteredPlugins() {
        Set<String> expected = Set.of(
                PhysicalOutputVerifierPluginRegistry.LEGACY_TABLE,
                OdsOrderPocRow.TABLE,
                OdsPaymentPocRow.TABLE,
                OdsMeituanOrderRow.TABLE,
                DwdMeituanOrderRow.TABLE,
                DimMeituanOrderStatusRow.TABLE,
                DwsMeituanOrderStatusDailyRow.TABLE);

        assertThat(PhysicalOutputVerifierPluginRegistry.defaultAllowedTables()).isEqualTo(expected);
        assertThat(allPlugins().stream().map(PhysicalOutputVerifierPlugin::table).toList())
                .containsExactlyInAnyOrderElementsOf(expected.stream()
                        .filter(table -> !PhysicalOutputVerifierPluginRegistry.LEGACY_TABLE.equals(table))
                        .toList());
    }

    /**
     * 每个插件的 {@code table()} 必须与其行契约声明的表名逐字相等，
     * 否则定位符白名单、插件索引与 {@code DESC} 目标会指向不同的表。
     */
    @Test
    void everyPluginTableMatchesItsRowContract() {
        assertThat(new OdsOrderPocVerificationPlugin(jdbc).table()).isEqualTo(OdsOrderPocRow.TABLE);
        assertThat(new OdsPaymentPocVerificationPlugin(jdbc).table()).isEqualTo(OdsPaymentPocRow.TABLE);
        assertThat(new OdsMeituanOrderVerificationPlugin(jdbc).table()).isEqualTo(OdsMeituanOrderRow.TABLE);
        assertThat(new DwdMeituanOrderVerificationPlugin(jdbc).table()).isEqualTo(DwdMeituanOrderRow.TABLE);
        assertThat(new DimMeituanOrderStatusVerificationPlugin(jdbc).table())
                .isEqualTo(DimMeituanOrderStatusRow.TABLE);
        assertThat(new DwsMeituanOrderStatusDailyVerificationPlugin(jdbc).table())
                .isEqualTo(DwsMeituanOrderStatusDailyRow.TABLE);
    }

    /** 平台通用插件与业务专属插件必须分处不同包：平台包不感知业务表。 */
    @Test
    void businessPluginsLiveOutsideThePlatformPackage() {
        assertThat(OdsOrderPocVerificationPlugin.class.getPackageName())
                .isEqualTo("com.mtx.dataplatform.platformmanagement.publication.manifest");
        assertThat(OdsPaymentPocVerificationPlugin.class.getPackageName())
                .isEqualTo("com.mtx.dataplatform.platformmanagement.publication.manifest");

        List<Class<?>> businessPlugins = List.of(
                OdsMeituanOrderVerificationPlugin.class,
                DwdMeituanOrderVerificationPlugin.class,
                DimMeituanOrderStatusVerificationPlugin.class,
                DwsMeituanOrderStatusDailyVerificationPlugin.class);
        for (Class<?> plugin : businessPlugins) {
            assertThat(plugin.getPackageName())
                    .isEqualTo("com.mtx.dataplatform.platformmanagement.publication.manifest.meituan");
        }
    }

    private List<PhysicalOutputVerifierPlugin> allPlugins() {
        return List.of(
                new OdsOrderPocVerificationPlugin(jdbc),
                new OdsPaymentPocVerificationPlugin(jdbc),
                new OdsMeituanOrderVerificationPlugin(jdbc),
                new DwdMeituanOrderVerificationPlugin(jdbc),
                new DimMeituanOrderStatusVerificationPlugin(jdbc),
                new DwsMeituanOrderStatusDailyVerificationPlugin(jdbc));
    }

    private static PhysicalOutputVerifierPlugin plugin(String table, String ignored) {
        return new PhysicalOutputVerifierPlugin() {
            @Override
            public String table() {
                return table;
            }

            @Override
            public PhysicalOutputVerifier.VerificationResult verify(
                    PhysicalOutputVerifier.VerificationRequest request,
                    DorisPhysicalLocators.ParsedLocator locator) {
                throw new UnsupportedOperationException(ignored);
            }
        };
    }
}
