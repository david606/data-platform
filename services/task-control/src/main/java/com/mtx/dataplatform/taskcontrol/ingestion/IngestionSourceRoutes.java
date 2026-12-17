package com.mtx.dataplatform.taskcontrol.ingestion;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.HashMap;
import java.util.Map;

/** 将外部来源稳定映射到不可变 Pipeline 版本与任务类型；不在事件中接受调用方指定路由。 */
@ConfigurationProperties(prefix = "task-control.ingestion")
public class IngestionSourceRoutes {
    private Map<String, Route> routes = new HashMap<>();

    public Map<String, Route> getRoutes() { return routes; }
    public void setRoutes(Map<String, Route> routes) { this.routes = routes == null ? new HashMap<>() : routes; }

    public record Route(String pipelineId, String pipelineVersion, String taskType) {}
}
