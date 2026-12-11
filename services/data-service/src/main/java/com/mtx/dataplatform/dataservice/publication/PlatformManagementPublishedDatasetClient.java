package com.mtx.dataplatform.dataservice.publication;

import com.mtx.dataplatform.contracts.PublishedDatasetSnapshot;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;

import java.util.Optional;

/**
 * <pre>
 * Platform Management Published Dataset 客户端
 * 用途：通过内部只读接口解析 Published Pointer；Data Service 不连接控制面数据库。
 * 1. 只有 HTTP 404 表示 Dataset 当前尚无已发布版本；其他 HTTP/网络错误保持失败。
 * 2. 返回后再次核对 Dataset ID 和快照成员数量，避免错误路由或不完整响应被当作有效版本。
 * 3. 本客户端只获取版本快照，不执行 Doris 查询或发布操作。
 * </pre>
 */
@Component
public class PlatformManagementPublishedDatasetClient {

    private final RestClient restClient;

    @Autowired
    public PlatformManagementPublishedDatasetClient(
            @Value("${platform.integrations.platform-management.base-url:http://127.0.0.1:8083}")
            String baseUrl
    ) {
        this(RestClient.builder().baseUrl(baseUrl).build());
    }

    PlatformManagementPublishedDatasetClient(RestClient restClient) {
        this.restClient = restClient;
    }

    public Optional<PublishedDatasetSnapshot> findPublished(String datasetId) {
        if (datasetId == null || datasetId.isBlank()) {
            throw new IllegalArgumentException("datasetId must not be blank");
        }
        final PublishedDatasetSnapshot snapshot;
        try {
            snapshot = restClient.get()
                    .uri("/internal/datasets/{datasetId}/published-version", datasetId)
                    .retrieve()
                    .body(PublishedDatasetSnapshot.class);
        } catch (HttpClientErrorException.NotFound notFound) {
            return Optional.empty();
        }
        if (snapshot == null) {
            throw new IllegalStateException("Platform Management returned an empty Published Dataset snapshot");
        }
        if (!datasetId.equals(snapshot.datasetId()) || snapshot.members().size() != snapshot.memberCount()) {
            throw new IllegalStateException("Platform Management Published Dataset snapshot does not match the request");
        }
        return Optional.of(snapshot);
    }
}
