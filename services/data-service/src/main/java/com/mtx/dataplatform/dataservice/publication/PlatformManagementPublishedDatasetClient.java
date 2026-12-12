package com.mtx.dataplatform.dataservice.publication;

import com.mtx.dataplatform.contracts.PublishedDatasetSnapshot;
import com.mtx.dataplatform.dataservice.queryexecution.QueryExecutionDeadline;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;

import java.util.Optional;

/**
 * Platform Management Published Dataset 客户端。
 *
 * <p>通过内部只读接口解析 Published Pointer；Data Service 不连接控制面数据库。
 * 只有 HTTP 404 表示 Dataset 当前尚无已发布版本，其他 HTTP 状态和普通网络错误保持原异常。
 * 返回后再次核对 Dataset ID 和快照成员数量。本客户端只获取版本快照，不执行 Doris 查询或发布操作。</p>
 *
 * <p>查询执行路径传入入口创建的同一个 Deadline。每次请求前重新读取剩余纳秒；
 * 预算耗尽时不发起 HTTP。生产传输按该次剩余预算设置 JDK 连接超时和读取超时。
 * 由该预算产生的 HTTP 超时归类为执行超时，不改变 404 的空结果语义。
 * 测试注入的 RestClient 保留其请求工厂，供 MockRestServiceServer 继续拦截。</p>
 */
@Component
public class PlatformManagementPublishedDatasetClient {

    private final DeadlineBoundPublicationCaller caller;

    @Autowired
    public PlatformManagementPublishedDatasetClient(
            @Value("${platform.integrations.platform-management.base-url:http://127.0.0.1:8083}")
            String baseUrl
    ) {
        this(DeadlineBoundPublicationCaller.forBaseUrl(baseUrl, new JdkPublicationHttpTransport()));
    }

    /** 测试注入已绑定 MockRestServiceServer 的 RestClient，不替换其请求工厂。 */
    PlatformManagementPublishedDatasetClient(RestClient restClient) {
        this(DeadlineBoundPublicationCaller.forInjectedClient(restClient));
    }

    /** 测试或生产替换传输层，用于观察剩余预算或接入 JDK 超时实现。 */
    PlatformManagementPublishedDatasetClient(String baseUrl, PublicationHttpTransport transport) {
        this(DeadlineBoundPublicationCaller.forBaseUrl(baseUrl, transport));
    }

    private PlatformManagementPublishedDatasetClient(DeadlineBoundPublicationCaller caller) {
        this.caller = caller;
    }

    public Optional<PublishedDatasetSnapshot> findPublished(String datasetId) {
        return findPublished(datasetId, null);
    }

    /**
     * 按给定 Deadline 的当前剩余预算获取已发布快照。
     * {@code deadline} 为 null 时不套用查询执行预算，供独立解析 API 和现有 HTTP 测试使用。
     */
    public Optional<PublishedDatasetSnapshot> findPublished(
            String datasetId,
            QueryExecutionDeadline deadline
    ) {
        if (datasetId == null || datasetId.isBlank()) {
            throw new IllegalArgumentException("datasetId must not be blank");
        }
        final PublishedDatasetSnapshot snapshot;
        try {
            snapshot = caller.invoke(deadline, restClient -> restClient.get()
                    .uri("/internal/datasets/{datasetId}/published-version", datasetId)
                    .retrieve()
                    .body(PublishedDatasetSnapshot.class));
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
