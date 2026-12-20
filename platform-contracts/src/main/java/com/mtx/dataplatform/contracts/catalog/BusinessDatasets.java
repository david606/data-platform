package com.mtx.dataplatform.contracts.catalog;

import java.util.ArrayList;
import java.util.List;
import java.util.ServiceConfigurationError;
import java.util.ServiceLoader;

/**
 * 业务数据集声明的发现入口。
 *
 * <p>用途：让「新增业务数据集」只发生在业务侧，不需要修改任何平台代码。发现机制使用 JDK 标准
 * {@link ServiceLoader}，新增数据集时只需两步：</p>
 * <ol>
 *   <li>新增一个 {@link BusinessDatasetDefinition} 实现；</li>
 *   <li>在该模块的
 *       {@code src/main/resources/META-INF/services/com.mtx.dataplatform.contracts.catalog.BusinessDatasetDefinition}
 *       中追加实现类的全限定名（一行）。</li>
 * </ol>
 *
 * <p>平台服务（Platform Management / Data Service）只调用 {@link #load()}，不出现任何具体数据集的名字。
 * 因此新增或删除业务类型不需要改平台 Bootstrap 配置类，也不需要改中心分派代码。</p>
 *
 * <p>易误解行为：{@link ServiceLoader} 不保证跨实现的加载顺序，且会静默跳过无法实例化的实现。
 * 因此本类对 {@link ServiceConfigurationError} 采取失败关闭：配置写错必须让启动失败，
 * 而不是让某个数据集「悄悄不存在」。顺序无关性由 {@link DatasetCatalog} 的唯一性校验保证。</p>
 */
public final class BusinessDatasets {

    private BusinessDatasets() {
    }

    /**
     * 发现 classpath 上声明的全部业务数据集。
     *
     * @return 全部声明；未声明任何实现时返回空列表（平台仍可正常启动，只是没有业务数据集）
     * @throws IllegalStateException 某个实现无法加载或实例化
     */
    public static List<BusinessDatasetDefinition> load() {
        return load(BusinessDatasets.class.getClassLoader());
    }

    /** 指定 ClassLoader 的发现入口，供测试隔离类路径使用。 */
    public static List<BusinessDatasetDefinition> load(ClassLoader classLoader) {
        if (classLoader == null) {
            throw new IllegalArgumentException("classLoader must not be null");
        }
        List<BusinessDatasetDefinition> discovered = new ArrayList<>();
        try {
            for (BusinessDatasetDefinition definition : ServiceLoader.load(
                    BusinessDatasetDefinition.class, classLoader)) {
                if (definition == null) {
                    throw new IllegalStateException("BUSINESS_DATASET_DEFINITION_SERVICE_RETURNED_NULL");
                }
                discovered.add(definition);
            }
        } catch (ServiceConfigurationError error) {
            throw new IllegalStateException(
                    "BUSINESS_DATASET_DEFINITION_SERVICE_CONFIGURATION_INVALID", error);
        }
        return List.copyOf(discovered);
    }

    /** 用显式声明构造目录，供单元测试与不依赖 classpath 扫描的场景使用。 */
    public static DatasetCatalog catalogOf(BusinessDatasetDefinition... definitions) {
        if (definitions == null) {
            throw new IllegalArgumentException("definitions must not be null");
        }
        return new DatasetCatalog(List.of(definitions));
    }
}
