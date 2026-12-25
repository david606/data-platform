package com.mtx.dataplatform.platformmanagement.publication.manifest;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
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
 * <p><b>白名单完全由已注册插件派生（本类不再持有任何表名清单）</b>：
 * {@link #allowedLocatorTables()} 由「全部已注册插件的 {@code table()}」加上旧版回退表构成，
 * 是 Doris 物理定位符允许表名的<b>唯一</b>来源。因此「能解析的定位符」与「能核验的表」
 * 在构造上不可能不同步：新增一张表只需新增一个插件实现，<b>不再需要修改任何平台代码</b>，
 * 也就不存在「白名单漏改导致新表被 {@code PHYSICAL_LOCATOR_INVALID} 拒绝」这类失效模式。</p>
 *
 * <p><b>为什么旧版回退表必须单独列出</b>：{@code poc_events} 的核验由
 * {@link LegacyPocEventVerificationPlugin} 承担，但它<b>不是容器 Bean</b> —— 它由
 * {@code DorisPhysicalOutputVerifier} 直接构造，作为「未注册表的默认回退」。
 * 若白名单只取已注册插件，回退表本身就会先被定位符校验拒绝，既有回退行为随之失效。
 * 因此回退表是白名单中唯一不来自插件注册的固定项。</p>
 *
 * <p><b>未注册表仍走旧版回退</b>：不在注册表中的表不会被拒绝，而是由
 * {@code DorisPhysicalOutputVerifier} 交给旧版 {@code poc_events} 回退核验，
 * 保持抽取前的行为完全不变。</p>
 */
public final class PhysicalOutputVerifierPluginRegistry {

    /**
     * 旧版回退核验使用的物理表名。
     *
     * <p><b>这不是白名单</b>：它只标识 {@link LegacyPocEventVerificationPlugin} 读取的表，
     * 并作为白名单中唯一不来自插件注册的固定项。新增业务表<b>不应</b>在此增加任何常量。</p>
     */
    static final String LEGACY_TABLE = "poc_events";

    private final Map<String, PhysicalOutputVerifierPlugin> pluginsByTable;
    private final Set<String> allowedLocatorTables;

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

        // 白名单在此一次性派生：已注册插件的表名 + 旧版回退表。
        // 构造期算好而不是每次调用重算，使「注册」与「可解析」由同一份事实决定。
        Set<String> allowed = new LinkedHashSet<>(indexed.keySet());
        allowed.add(LEGACY_TABLE);
        this.allowedLocatorTables = Set.copyOf(allowed);
    }

    /** 按表名解析插件；未注册返回 {@code null}，由调用方决定回退。 */
    public PhysicalOutputVerifierPlugin resolve(String table) {
        return table == null ? null : pluginsByTable.get(table);
    }

    /** 已注册的表名，即由插件实际承担核验的表集合（不含旧版回退表）。 */
    public Set<String> registeredTables() {
        return pluginsByTable.keySet();
    }

    /**
     * Doris 物理定位符允许的表名集合，{@link DorisPhysicalLocators} 的唯一白名单来源。
     *
     * <p>= 全部已注册插件的 {@code table()} ∪ 旧版回退表。新增业务表无需修改本类：
     * 注册一个新插件即可同时获得「可核验」与「可解析」两种能力。</p>
     */
    public Set<String> allowedLocatorTables() {
        return allowedLocatorTables;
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
