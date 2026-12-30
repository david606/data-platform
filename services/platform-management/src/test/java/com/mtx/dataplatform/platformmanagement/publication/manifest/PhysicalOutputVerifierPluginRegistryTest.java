package com.mtx.dataplatform.platformmanagement.publication.manifest;

import com.mtx.dataplatform.contracts.example.AdsMeituanOrderDailyMetricRow;
import com.mtx.dataplatform.contracts.example.DimMeituanOrderStatusRow;
import com.mtx.dataplatform.contracts.example.DwdFuiouCandidateOrderHeaderRow;
import com.mtx.dataplatform.contracts.example.DwdFuiouPaymentSourceRow;
import com.mtx.dataplatform.contracts.example.DwdFuiouRefundSourceRow;
import com.mtx.dataplatform.contracts.example.DwdMeituanOrderRow;
import com.mtx.dataplatform.contracts.example.DwsMeituanOrderStatusDailyRow;
import com.mtx.dataplatform.contracts.example.OdsMeituanDeliveryRow;
import com.mtx.dataplatform.contracts.example.OdsMeituanMealRow;
import com.mtx.dataplatform.contracts.example.OdsMeituanOrderRow;
import com.mtx.dataplatform.contracts.example.OdsMeituanRefundRow;
import com.mtx.dataplatform.contracts.example.OdsFuiouOrderPushRow;
import com.mtx.dataplatform.contracts.example.OdsFuiouPaymentPushRow;
import com.mtx.dataplatform.contracts.example.DwdJdWaimaiOrderHeaderRow;
import com.mtx.dataplatform.contracts.example.OdsJdNewOrderRow;
import com.mtx.dataplatform.contracts.example.OdsJdOrderDetailQueryRow;
import com.mtx.dataplatform.contracts.example.OdsTaobaoOrderDetailQueryRow;
import com.mtx.dataplatform.contracts.example.OdsTaobaoRefundFoodQueryRow;
import com.mtx.dataplatform.contracts.example.DwdTaobaoShangouOrderHeaderRow;
import com.mtx.dataplatform.contracts.example.DwdTaobaoShangouOrderItemRow;
import com.mtx.dataplatform.contracts.example.OdsTaobaoShangouOrderRow;
import com.mtx.dataplatform.contracts.poc.OdsOrderPocRow;
import com.mtx.dataplatform.contracts.poc.OdsPaymentPocRow;
import com.mtx.dataplatform.platformmanagement.publication.manifest.meituan.AdsMeituanOrderDailyMetricVerificationPlugin;
import com.mtx.dataplatform.platformmanagement.publication.manifest.meituan.DimMeituanOrderStatusVerificationPlugin;
import com.mtx.dataplatform.platformmanagement.publication.manifest.meituan.DwdMeituanOrderVerificationPlugin;
import com.mtx.dataplatform.platformmanagement.publication.manifest.meituan.DwsMeituanOrderStatusDailyVerificationPlugin;
import com.mtx.dataplatform.platformmanagement.publication.manifest.meituan.OdsMeituanDeliveryVerificationPlugin;
import com.mtx.dataplatform.platformmanagement.publication.manifest.meituan.OdsMeituanMealVerificationPlugin;
import com.mtx.dataplatform.platformmanagement.publication.manifest.meituan.OdsMeituanOrderVerificationPlugin;
import com.mtx.dataplatform.platformmanagement.publication.manifest.meituan.OdsMeituanRefundVerificationPlugin;
import com.mtx.dataplatform.platformmanagement.publication.manifest.fuiou.DwdFuiouCandidateOrderHeaderVerificationPlugin;
import com.mtx.dataplatform.platformmanagement.publication.manifest.fuiou.OdsFuiouOrderPushVerificationPlugin;
import com.mtx.dataplatform.platformmanagement.publication.manifest.fuiou.DwdFuiouPaymentSourceVerificationPlugin;
import com.mtx.dataplatform.platformmanagement.publication.manifest.fuiou.DwdFuiouRefundSourceVerificationPlugin;
import com.mtx.dataplatform.platformmanagement.publication.manifest.fuiou.OdsFuiouPaymentPushVerificationPlugin;
import com.mtx.dataplatform.platformmanagement.publication.manifest.jd.DwdJdWaimaiOrderHeaderVerificationPlugin;
import com.mtx.dataplatform.platformmanagement.publication.manifest.jd.OdsJdNewOrderVerificationPlugin;
import com.mtx.dataplatform.platformmanagement.publication.manifest.jd.OdsJdOrderDetailQueryVerificationPlugin;
import com.mtx.dataplatform.platformmanagement.publication.manifest.taobao.OdsTaobaoOrderDetailQueryVerificationPlugin;
import com.mtx.dataplatform.platformmanagement.publication.manifest.taobao.OdsTaobaoRefundFoodQueryVerificationPlugin;
import com.mtx.dataplatform.platformmanagement.publication.manifest.taobao.DwdTaobaoShangouOrderHeaderVerificationPlugin;
import com.mtx.dataplatform.platformmanagement.publication.manifest.taobao.DwdTaobaoShangouOrderItemVerificationPlugin;
import com.mtx.dataplatform.platformmanagement.publication.manifest.taobao.OdsTaobaoShangouOrderVerificationPlugin;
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
     * 白名单必须由已注册插件派生，且注册一张新表就自动获得解析能力。
     *
     * <p><b>本测试断言的是「派生」而不是「等于某份固定清单」</b>：旧版测试把 7 张表写成
     * 字面量集合，导致每新增一张表都必须改测试——那正是本次要消除的失效模式。
     * 现在改为：白名单 == 全部已注册插件表 ∪ 旧版回退表，且对每个已注册表
     * 都能真正解析成功。</p>
     */
    @Test
    void locatorWhitelistIsDerivedFromRegisteredPlugins() {
        PhysicalOutputVerifierPluginRegistry registry = new PhysicalOutputVerifierPluginRegistry(allPlugins());
        Set<String> registered = allPlugins().stream()
                .map(PhysicalOutputVerifierPlugin::table)
                .collect(java.util.stream.Collectors.toSet());

        // 派生关系：白名单 = 已注册表 + 旧版回退表，不多不少。
        assertThat(registry.allowedLocatorTables())
                .isEqualTo(union(registered, PhysicalOutputVerifierPluginRegistry.LEGACY_TABLE));
        // registeredTables() 只反映插件，不含回退表。
        assertThat(registry.registeredTables()).isEqualTo(registered);
        assertThat(registry.registeredTables())
                .doesNotContain(PhysicalOutputVerifierPluginRegistry.LEGACY_TABLE);

        // 每个已注册表都必须在白名单内，并且能真实解析出该表名。
        for (String table : registered) {
            assertThat(registry.allowedLocatorTables()).contains(table);
            assertThat(DorisPhysicalLocators.parse(locatorOf(table), registry.allowedLocatorTables()).table())
                    .isEqualTo(table);
        }
        // 旧版回退表同样可解析（回退路径依赖它）。
        assertThat(DorisPhysicalLocators.parse(
                locatorOf(PhysicalOutputVerifierPluginRegistry.LEGACY_TABLE),
                registry.allowedLocatorTables()).table())
                .isEqualTo(PhysicalOutputVerifierPluginRegistry.LEGACY_TABLE);
    }

    /**
     * 新增一张表只需要注册一个插件，<b>不需要修改任何平台代码或测试清单</b>。
     *
     * <p>这是本次抽取的核心收益，必须由测试锁定：用一个此前不存在的表名注册插件，
     * 断言它立刻进入白名单并可解析；再断言未注册的同形表名仍被拒绝。</p>
     */
    @Test
    void registeringANewPluginTableExtendsTheWhitelistWithoutCodeChanges() {
        String newTable = "ads_metric_probe";
        PhysicalOutputVerifierPlugin extra = plugin(newTable, "probe");

        PhysicalOutputVerifierPluginRegistry registry =
                new PhysicalOutputVerifierPluginRegistry(concat(allPlugins(), extra));

        assertThat(registry.allowedLocatorTables()).contains(newTable);
        assertThat(DorisPhysicalLocators.parse(locatorOf(newTable), registry.allowedLocatorTables()).table())
                .isEqualTo(newTable);
        // 未注册的表仍被拒绝：白名单扩展不等于放开任意表名。
        assertThatThrownBy(() -> DorisPhysicalLocators.parse(
                locatorOf("ads_metric_probe_absent"), registry.allowedLocatorTables()))
                .isInstanceOf(IllegalArgumentException.class);
    }

    /** 空注册表时白名单只含旧版回退表，未注册表一律拒绝。 */
    @Test
    void emptyRegistryStillAllowsOnlyTheLegacyFallbackTable() {
        PhysicalOutputVerifierPluginRegistry registry =
                new PhysicalOutputVerifierPluginRegistry(List.of());

        assertThat(registry.allowedLocatorTables())
                .containsExactly(PhysicalOutputVerifierPluginRegistry.LEGACY_TABLE);
        assertThat(DorisPhysicalLocators.parse(
                locatorOf(PhysicalOutputVerifierPluginRegistry.LEGACY_TABLE),
                registry.allowedLocatorTables()).table())
                .isEqualTo(PhysicalOutputVerifierPluginRegistry.LEGACY_TABLE);
        assertThatThrownBy(() -> DorisPhysicalLocators.parse(
                locatorOf("ods_order_poc"), registry.allowedLocatorTables()))
                .isInstanceOf(IllegalArgumentException.class);
    }

    /** 缺失白名单必须失败关闭，不得退化为「放行任意表名」。 */
    @Test
    void nullOrEmptyAllowedTablesRejectEveryLocator() {
        assertThatThrownBy(() -> DorisPhysicalLocators.parse(locatorOf("ods_order_poc"), null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> DorisPhysicalLocators.parse(locatorOf("ods_order_poc"), Set.of()))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private static String locatorOf(String table) {
        return "doris://data_platform_poc/" + table + "/task-1/attempt-1/7/3";
    }

    private static Set<String> union(Set<String> tables, String extra) {
        Set<String> all = new java.util.LinkedHashSet<>(tables);
        all.add(extra);
        return Set.copyOf(all);
    }

    private static List<PhysicalOutputVerifierPlugin> concat(
            List<PhysicalOutputVerifierPlugin> base, PhysicalOutputVerifierPlugin extra) {
        List<PhysicalOutputVerifierPlugin> all = new java.util.ArrayList<>(base);
        all.add(extra);
        return List.copyOf(all);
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
        assertThat(new OdsMeituanRefundVerificationPlugin(jdbc).table()).isEqualTo(OdsMeituanRefundRow.TABLE);
        assertThat(new OdsMeituanDeliveryVerificationPlugin(jdbc).table()).isEqualTo(OdsMeituanDeliveryRow.TABLE);
        assertThat(new OdsMeituanMealVerificationPlugin(jdbc).table()).isEqualTo(OdsMeituanMealRow.TABLE);
        assertThat(new OdsTaobaoShangouOrderVerificationPlugin(jdbc).table())
                .isEqualTo(OdsTaobaoShangouOrderRow.TABLE);
        assertThat(new OdsTaobaoOrderDetailQueryVerificationPlugin(jdbc).table())
                .isEqualTo(OdsTaobaoOrderDetailQueryRow.TABLE);
        assertThat(new OdsTaobaoRefundFoodQueryVerificationPlugin(jdbc).table())
                .isEqualTo(OdsTaobaoRefundFoodQueryRow.TABLE);
        assertThat(new DwdTaobaoShangouOrderHeaderVerificationPlugin(jdbc).table())
                .isEqualTo(DwdTaobaoShangouOrderHeaderRow.TABLE);
        assertThat(new DwdTaobaoShangouOrderItemVerificationPlugin(jdbc).table())
                .isEqualTo(DwdTaobaoShangouOrderItemRow.TABLE);
        assertThat(new OdsFuiouOrderPushVerificationPlugin(jdbc).table())
                .isEqualTo(OdsFuiouOrderPushRow.TABLE);
        assertThat(new DwdFuiouCandidateOrderHeaderVerificationPlugin(jdbc).table())
                .isEqualTo(DwdFuiouCandidateOrderHeaderRow.TABLE);
        assertThat(new OdsFuiouPaymentPushVerificationPlugin(jdbc).table())
                .isEqualTo(OdsFuiouPaymentPushRow.TABLE);
        assertThat(new DwdFuiouPaymentSourceVerificationPlugin(jdbc).table())
                .isEqualTo(DwdFuiouPaymentSourceRow.TABLE);
        assertThat(new DwdFuiouRefundSourceVerificationPlugin(jdbc).table())
                .isEqualTo(DwdFuiouRefundSourceRow.TABLE);
        assertThat(new OdsJdNewOrderVerificationPlugin(jdbc).table())
                .isEqualTo(OdsJdNewOrderRow.TABLE);
        assertThat(new OdsJdOrderDetailQueryVerificationPlugin(jdbc).table())
                .isEqualTo(OdsJdOrderDetailQueryRow.TABLE);
        assertThat(new DwdJdWaimaiOrderHeaderVerificationPlugin(jdbc).table())
                .isEqualTo(DwdJdWaimaiOrderHeaderRow.TABLE);
        assertThat(new DwdMeituanOrderVerificationPlugin(jdbc).table()).isEqualTo(DwdMeituanOrderRow.TABLE);
        assertThat(new DimMeituanOrderStatusVerificationPlugin(jdbc).table())
                .isEqualTo(DimMeituanOrderStatusRow.TABLE);
        assertThat(new DwsMeituanOrderStatusDailyVerificationPlugin(jdbc).table())
                .isEqualTo(DwsMeituanOrderStatusDailyRow.TABLE);
        assertThat(new AdsMeituanOrderDailyMetricVerificationPlugin(jdbc).table())
                .isEqualTo(AdsMeituanOrderDailyMetricRow.TABLE);
    }

    /** 平台通用插件与业务专属插件必须分处不同包：平台包不感知业务表。 */
    @Test
    void businessPluginsLiveOutsideThePlatformPackage() {
        assertThat(OdsOrderPocVerificationPlugin.class.getPackageName())
                .isEqualTo("com.mtx.dataplatform.platformmanagement.publication.manifest");
        assertThat(OdsPaymentPocVerificationPlugin.class.getPackageName())
                .isEqualTo("com.mtx.dataplatform.platformmanagement.publication.manifest");

        List<Class<?>> meituanPlugins = List.of(
                OdsMeituanOrderVerificationPlugin.class,
                OdsMeituanRefundVerificationPlugin.class,
                OdsMeituanDeliveryVerificationPlugin.class,
                OdsMeituanMealVerificationPlugin.class,
                DwdMeituanOrderVerificationPlugin.class,
                DimMeituanOrderStatusVerificationPlugin.class,
                DwsMeituanOrderStatusDailyVerificationPlugin.class,
                AdsMeituanOrderDailyMetricVerificationPlugin.class);
        for (Class<?> plugin : meituanPlugins) {
            assertThat(plugin.getPackageName())
                    .isEqualTo("com.mtx.dataplatform.platformmanagement.publication.manifest.meituan");
        }
        assertThat(OdsTaobaoShangouOrderVerificationPlugin.class.getPackageName())
                .isEqualTo("com.mtx.dataplatform.platformmanagement.publication.manifest.taobao");
        assertThat(OdsTaobaoOrderDetailQueryVerificationPlugin.class.getPackageName())
                .isEqualTo("com.mtx.dataplatform.platformmanagement.publication.manifest.taobao");
        assertThat(OdsTaobaoRefundFoodQueryVerificationPlugin.class.getPackageName())
                .isEqualTo("com.mtx.dataplatform.platformmanagement.publication.manifest.taobao");
        assertThat(DwdTaobaoShangouOrderHeaderVerificationPlugin.class.getPackageName())
                .isEqualTo("com.mtx.dataplatform.platformmanagement.publication.manifest.taobao");
        assertThat(DwdTaobaoShangouOrderItemVerificationPlugin.class.getPackageName())
                .isEqualTo("com.mtx.dataplatform.platformmanagement.publication.manifest.taobao");
        assertThat(OdsFuiouOrderPushVerificationPlugin.class.getPackageName())
                .isEqualTo("com.mtx.dataplatform.platformmanagement.publication.manifest.fuiou");
        assertThat(DwdFuiouCandidateOrderHeaderVerificationPlugin.class.getPackageName())
                .isEqualTo("com.mtx.dataplatform.platformmanagement.publication.manifest.fuiou");
        assertThat(OdsFuiouPaymentPushVerificationPlugin.class.getPackageName())
                .isEqualTo("com.mtx.dataplatform.platformmanagement.publication.manifest.fuiou");
        assertThat(DwdFuiouPaymentSourceVerificationPlugin.class.getPackageName())
                .isEqualTo("com.mtx.dataplatform.platformmanagement.publication.manifest.fuiou");
        assertThat(DwdFuiouRefundSourceVerificationPlugin.class.getPackageName())
                .isEqualTo("com.mtx.dataplatform.platformmanagement.publication.manifest.fuiou");
        assertThat(OdsJdNewOrderVerificationPlugin.class.getPackageName())
                .isEqualTo("com.mtx.dataplatform.platformmanagement.publication.manifest.jd");
        assertThat(OdsJdOrderDetailQueryVerificationPlugin.class.getPackageName())
                .isEqualTo("com.mtx.dataplatform.platformmanagement.publication.manifest.jd");
        assertThat(DwdJdWaimaiOrderHeaderVerificationPlugin.class.getPackageName())
                .isEqualTo("com.mtx.dataplatform.platformmanagement.publication.manifest.jd");
    }

    private List<PhysicalOutputVerifierPlugin> allPlugins() {
        return List.of(
                new OdsOrderPocVerificationPlugin(jdbc),
                new OdsPaymentPocVerificationPlugin(jdbc),
                new OdsMeituanOrderVerificationPlugin(jdbc),
                new OdsMeituanRefundVerificationPlugin(jdbc),
                new OdsMeituanDeliveryVerificationPlugin(jdbc),
                new OdsMeituanMealVerificationPlugin(jdbc),
                new OdsTaobaoShangouOrderVerificationPlugin(jdbc),
                new OdsTaobaoOrderDetailQueryVerificationPlugin(jdbc),
                new OdsTaobaoRefundFoodQueryVerificationPlugin(jdbc),
                new DwdTaobaoShangouOrderHeaderVerificationPlugin(jdbc),
                new DwdTaobaoShangouOrderItemVerificationPlugin(jdbc),
                new OdsFuiouOrderPushVerificationPlugin(jdbc),
                new DwdFuiouCandidateOrderHeaderVerificationPlugin(jdbc),
                new OdsFuiouPaymentPushVerificationPlugin(jdbc),
                new DwdFuiouPaymentSourceVerificationPlugin(jdbc),
                new DwdFuiouRefundSourceVerificationPlugin(jdbc),
                new OdsJdNewOrderVerificationPlugin(jdbc),
                new OdsJdOrderDetailQueryVerificationPlugin(jdbc),
                new DwdJdWaimaiOrderHeaderVerificationPlugin(jdbc),
                new DwdMeituanOrderVerificationPlugin(jdbc),
                new DimMeituanOrderStatusVerificationPlugin(jdbc),
                new DwsMeituanOrderStatusDailyVerificationPlugin(jdbc),
                new AdsMeituanOrderDailyMetricVerificationPlugin(jdbc));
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
