package com.mtx.dataplatform.taskcontrol.ingestion;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/**
 * 启用 {@link IngestionSourceRoutes} 配置绑定。
 *
 * <p>路由内容来自 {@code task-control.ingestion.routes}（YAML 或环境变量覆盖）；
 * 启动期校验由 {@link IngestionSourceRouteValidator} 完成。</p>
 */
@Configuration
@EnableConfigurationProperties(IngestionSourceRoutes.class)
public class IngestionConfiguration {
}
