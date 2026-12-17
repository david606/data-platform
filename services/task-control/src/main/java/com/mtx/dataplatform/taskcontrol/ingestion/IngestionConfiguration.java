package com.mtx.dataplatform.taskcontrol.ingestion;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

@Configuration
@EnableConfigurationProperties(IngestionSourceRoutes.class)
public class IngestionConfiguration {
}
