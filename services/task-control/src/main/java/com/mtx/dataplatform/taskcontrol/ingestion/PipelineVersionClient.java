package com.mtx.dataplatform.taskcontrol.ingestion;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

import java.time.Duration;

/** 只读取指定 Pipeline 的精确版本；不查询 latest，也不缓存生命周期状态。 */
@Component
public class PipelineVersionClient {
    private final RestClient client;

    public PipelineVersionClient(
            @Value("${task-control.pipeline.base-url:http://pipeline:8085}") String baseUrl,
            @Value("${task-control.pipeline.connect-timeout:2s}") Duration connectTimeout,
            @Value("${task-control.pipeline.read-timeout:5s}") Duration readTimeout) {
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(connectTimeout);
        requestFactory.setReadTimeout(readTimeout);
        this.client = RestClient.builder()
                .baseUrl(baseUrl)
                .requestFactory(requestFactory)
                .build();
    }

    public void requirePublished(String pipelineId, String pipelineVersion) {
        try {
            Version version = client.get()
                    .uri("/internal/pipelines/{pipelineId}/versions/{pipelineVersion}", pipelineId, pipelineVersion)
                    .retrieve()
                    .body(Version.class);
            if (version == null || !pipelineId.equals(version.pipelineId())
                    || !pipelineVersion.equals(version.pipelineVersion())
                    || !"PUBLISHED".equals(version.status())) {
                throw new IllegalStateException("PIPELINE_VERSION_NOT_PUBLISHED");
            }
        } catch (RestClientResponseException exception) {
            if (exception.getStatusCode().value() == 404) {
                throw new IllegalStateException("PIPELINE_VERSION_NOT_FOUND", exception);
            }
            throw new IllegalStateException("PIPELINE_VERSION_LOOKUP_FAILED", exception);
        }
    }

    private record Version(String pipelineId, String pipelineVersion, String status) {}
}
