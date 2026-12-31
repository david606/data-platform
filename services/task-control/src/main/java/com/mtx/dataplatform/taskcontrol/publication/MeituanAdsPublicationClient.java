package com.mtx.dataplatform.taskcontrol.publication;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.time.Duration;
import java.util.Map;

/**
 * 调用 Platform Management 既有 ADS 发布编排。不创建 Task，不写 Pointer。
 *
 * <p>与 {@link MeituanOdsPublicationClient} / {@link MeituanDwdPublicationClient} /
 * {@link MeituanDimPublicationClient} / {@link MeituanDwsPublicationClient} 同构：
 * Task Control 只负责「发现已成功的 ADS Task 并请求发布」，发布所需的 Manifest、Validation、
 * Pointer 语义全部留在 Platform Management，避免在 Task Control 复制发布控制面。</p>
 */
@Component
public class MeituanAdsPublicationClient {

    private final RestClient restClient;

    @Autowired
    public MeituanAdsPublicationClient(
            @Value("${task-control.integrations.platform-management.base-url:http://127.0.0.1:8083}") String baseUrl,
            @Value("${task-control.integrations.platform-management.connect-timeout:2s}") Duration connectTimeout,
            @Value("${task-control.integrations.platform-management.read-timeout:5s}") Duration readTimeout) {
        this(restClient(baseUrl, connectTimeout, readTimeout));
    }

    MeituanAdsPublicationClient(RestClient restClient) {
        this.restClient = restClient;
    }

    public void publish(MeituanAdsPublicationTrigger.Candidate candidate) {
        restClient.post()
                .uri("/internal/meituan-ads-publications")
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of(
                        "taskId", candidate.taskId(),
                        "attemptId", candidate.attemptId(),
                        "fencingToken", candidate.fencingToken(),
                        "eventId", candidate.eventId(),
                        "pipelineId", candidate.pipelineId(),
                        "pipelineVersion", candidate.pipelineVersion(),
                        "inputManifestRef", candidate.inputManifestRef(),
                        "inputManifestDigest", candidate.inputManifestDigest()))
                .retrieve()
                .toBodilessEntity();
    }

    private static RestClient restClient(String baseUrl, Duration connectTimeout, Duration readTimeout) {
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(connectTimeout);
        requestFactory.setReadTimeout(readTimeout);
        return RestClient.builder()
                .baseUrl(baseUrl)
                .requestFactory(requestFactory)
                .build();
    }
}
