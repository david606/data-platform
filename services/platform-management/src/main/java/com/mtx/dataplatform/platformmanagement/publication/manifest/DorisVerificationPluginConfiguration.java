package com.mtx.dataplatform.platformmanagement.publication.manifest;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.List;

/**
 * 按表物理核验插件的装配。
 *
 * <p><b>插件由容器自动发现</b>：本配置只把容器内全部 {@link PhysicalOutputVerifierPlugin}
 * 收集进 {@link PhysicalOutputVerifierPluginRegistry}，不逐一列举具体实现。
 * 因此平台代码<b>不出现任何业务表名或业务实现类名</b>；新增业务表时，
 * 只需在业务包内新增一个带 {@code @Component} 的实现，无需修改本文件或分派器。</p>
 *
 * <p><b>为什么注册表用显式 Bean 而非组件扫描</b>：注册表要在<b>构造时</b>完成
 * 「同一张表只能有一个实现，重复即失败」的校验。把它声明为 Bean 可以让冲突在装配阶段
 * 就暴露，而不是等到第一次核验请求。</p>
 *
 * <p><b>不引入第二套注册体系</b>：这里只是把既有 SPI 的实现收集进一个普通 Bean，
 * 没有插件生命周期、没有动态加载、没有独立配置文件。</p>
 */
@Configuration
public class DorisVerificationPluginConfiguration {

    private static final Logger log = LoggerFactory.getLogger(DorisVerificationPluginConfiguration.class);

    @Bean
    public PhysicalOutputVerifierPluginRegistry physicalOutputVerifierPluginRegistry(
            List<PhysicalOutputVerifierPlugin> plugins) {
        PhysicalOutputVerifierPluginRegistry registry = new PhysicalOutputVerifierPluginRegistry(plugins);
        log.info("Registered physical output verifier plugins: tables={}", registry.tables());
        return registry;
    }
}
