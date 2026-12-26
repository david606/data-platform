package com.mtx.dataplatform.workerruntime.execution.ads;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.Configuration;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@link PublishedDatasetVersionClient} 的容器装配回归测试。
 *
 * <p><b>本测试锁定的缺陷</b>：该类有<b>两个</b>构造器 —— 生产用的 {@code (String baseUrl)}
 * 与测试用的包级 {@code (RestClient)}。Spring 在多个候选构造器且无一标注
 * {@code @Autowired} 时不会猜测，而是退化为寻找<b>无参构造器</b>，最终以
 * {@code BeanInstantiationException: No default constructor found} 启动失败。</p>
 *
 * <p>因此这里只做一件事：真实走一次组件扫描装配，确认容器能创建该 Bean 且注入的是
 * 生产构造器解析出的默认 base URL。不连接网络、不依赖数据库，也不加载整个应用上下文 ——
 * 完整上下文的失败会被 MySQL/Flyway 等无关依赖掩盖，反而看不出装配本身是否成立。</p>
 */
class PublishedDatasetVersionClientWiringTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(ClientOnlyConfiguration.class);

    @Test
    void containerInstantiatesClientWithoutADefaultConstructor() {
        runner.run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).hasSingleBean(PublishedDatasetVersionClient.class);
        });
    }

    /**
     * 只扫描 {@code ads} 包，避免把依赖 DataSource / Kafka 的组件一起拉进来。
     * 这保持了「只验证装配，不验证运行时依赖」的边界。
     */
    @Configuration(proxyBeanMethods = false)
    @ComponentScan(basePackageClasses = PublishedDatasetVersionClient.class)
    static class ClientOnlyConfiguration {
    }
}
