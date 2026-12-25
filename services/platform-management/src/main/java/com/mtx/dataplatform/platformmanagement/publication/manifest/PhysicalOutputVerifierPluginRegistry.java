package com.mtx.dataplatform.platformmanagement.publication.manifest;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 按 {@link PhysicalOutputVerifierPlugin#table()} 索引按表核验插件。
 *
 * <p><b>为什么用启动期唯一性校验</b>：同一张表若有两个核验实现，物理裁决结果将取决于注入顺序，
 * 这是不可接受的。因此重复注册直接让应用启动失败，而不是任选一个 ——
 * 与 {@code WorkerExecutorRegistry}、{@code ValidationRuleRegistry}、{@code PhysicalReaderRegistry}
 * 保持同一纪律。</p>
 *
 * <p><b>白名单由注册表派生</b>：{@link #registeredTables()} 是 Doris 物理定位符允许表名的唯一来源，
 * 使「能解析的定位符」与「能核验的表」不可能再不同步。抽取前这两处是两份手写清单，
 * 新增表时容易只改一处。</p>
 *
 * <p><b>未注册表仍走旧版回退</b>：不在注册表中的表不会被拒绝，而是由
 * {@code DorisPhysicalOutputVerifier} 交给旧版 {@code poc_events} 回退核验，
 * 保持抽取前的行为完全不变。</p>
 */
public final class PhysicalOutputVerifierPluginRegistry {

    /**
     * Doris 物理表名的唯一权威清单。
     *
     * <p>定位符白名单（{@link DorisPhysicalLocators}）由此派生，各插件也以自己的行契约声明
     * 同一表名；三者一致由 {@code PhysicalOutputVerifierPluginRegistryTest} 断言。
     * 抽取前这些表名分散在 {@code ALLOWED_TABLES} 与 verifier 的 if/else 分支两处，
     * 新增表时漏改任一处会静默失效。</p>
     */
    static final String LEGACY_TABLE = "poc_events";
    static final String ODS_ORDER_TABLE = "ods_order_poc";
    static final String ODS_PAYMENT_TABLE = "ods_payment_poc";
    static final String ODS_MEITUAN_ORDER_TABLE = "ods_meituan_order";
    static final String DWD_MEITUAN_ORDER_TABLE = "dwd_meituan_order";
    static final String DIM_MEITUAN_ORDER_STATUS_TABLE = "dim_meituan_order_status";
    static final String DWS_MEITUAN_ORDER_STATUS_DAILY_TABLE = "dws_meituan_order_status_daily";

    /** 默认允许的 7 张表：与 {@code defaultPlugins(...)} 注册的插件一一对应。 */
    static Set<String> defaultAllowedTables() {
        return Set.of(
                LEGACY_TABLE, ODS_ORDER_TABLE, ODS_PAYMENT_TABLE,
                ODS_MEITUAN_ORDER_TABLE, DWD_MEITUAN_ORDER_TABLE, DIM_MEITUAN_ORDER_STATUS_TABLE,
                DWS_MEITUAN_ORDER_STATUS_DAILY_TABLE);
    }

    private final Map<String, PhysicalOutputVerifierPlugin> pluginsByTable;

    public PhysicalOutputVerifierPluginRegistry(Collection<PhysicalOutputVerifierPlugin> plugins) {
        Map<String, PhysicalOutputVerifierPlugin> indexed = new LinkedHashMap<>();
        for (PhysicalOutputVerifierPlugin plugin : plugins == null ? List.<PhysicalOutputVerifierPlugin>of() : plugins) {
            if (plugin == null) {
                throw new IllegalStateException("NULL_PHYSICAL_OUTPUT_VERIFIER_PLUGIN");
            }
            String table = plugin.table();
            if (table == null || table.isBlank()) {
                throw new IllegalStateException("INVALID_PHYSICAL_OUTPUT_VERIFIER_PLUGIN_TABLE:"
                        + plugin.getClass().getName());
            }
            PhysicalOutputVerifierPlugin previous = indexed.putIfAbsent(table, plugin);
            if (previous != null) {
                throw new IllegalStateException(duplicateMessage(
                        table, previous.getClass().getName(), plugin.getClass().getName()));
            }
        }
        this.pluginsByTable = Map.copyOf(indexed);
    }

    /** 按表名解析插件；未注册返回 {@code null}，由调用方决定回退。 */
    public PhysicalOutputVerifierPlugin resolve(String table) {
        return table == null ? null : pluginsByTable.get(table);
    }

    /** 已注册的表名，即 Doris 物理定位符允许的表名集合。 */
    public Set<String> registeredTables() {
        return pluginsByTable.keySet();
    }

    /** 已注册的表名，按注册顺序；用于启动日志与诊断。 */
    public List<String> tables() {
        return List.copyOf(pluginsByTable.keySet());
    }

    private static String duplicateMessage(String table, String first, String second) {
        return "DUPLICATE_PHYSICAL_OUTPUT_VERIFIER_PLUGIN_TABLE:" + table
                + " [declared by " + first + " and " + second + "]"
                + "; each physical table must have exactly one verification plugin";
    }
}
