package com.mtx.dataplatform.workerruntime.execution.ads;

import com.mtx.dataplatform.contracts.PublishedDatasetSnapshot;
import com.mtx.dataplatform.contracts.PublishedDatasetVersionIdList;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;

import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * 只读查询 Platform Management 的已发布版本快照。
 *
 * <p><b>为什么必须走控制面而不是直读 Doris</b>：ADS 只能消费「已发布」的 DWS 输入。
 * 若直接 {@code SELECT * FROM dws_meituan_order_status_daily WHERE stat_date = ?}，
 * 就会把<b>尚未发布、已回滚或从未被接受</b>的物理行当作合法输入 —— 那等于绕过发布边界。
 * 因此本客户端只向控制面索取「当前 Published Pointer 指向的 dataset_version 及其 Manifest 成员」，
 * 由控制面决定哪些行属于已发布集合。</p>
 *
 * <p><b>本类不解析 Pointer、不判断发布状态、不读数据库</b>：这些事实的唯一权威是
 * Platform Management。它只做一次 HTTP 读取并把结果交给调用方；
 * 404 表示「当前没有已发布版本」，其余状态与网络错误原样上抛，不降级为空输入。</p>
 *
 * <p>连接超时由 RestClient 的请求工厂决定；本类不配置重试 —— 未发布的拒绝不能被重试掩盖。</p>
 */
@Component
public class PublishedDatasetVersionClient {

    private final RestClient restClient;

    /**
     * 生产装配入口。
     *
     * <p>本类有两个构造器（生产 + 测试注入 RestClient），Spring 无法自行判定用哪个，
     * 会退化为寻找无参构造器并失败。因此显式标注 {@code @Autowired} 指定生产构造器，
     * 测试用的包级构造器保持不被容器选用。</p>
     */
    @Autowired
    public PublishedDatasetVersionClient(
            @Value("${platform.integrations.platform-management.base-url:http://127.0.0.1:8083}")
            String baseUrl
    ) {
        this(RestClient.builder().baseUrl(Objects.requireNonNull(baseUrl, "baseUrl")).build());
    }

    /** 测试入口：注入已绑定 MockRestServiceServer 的 RestClient。 */
    PublishedDatasetVersionClient(RestClient restClient) {
        this.restClient = Objects.requireNonNull(restClient, "restClient");
    }

    /**
     * 读取指定数据集的当前已发布版本快照。
     *
     * @return 已发布快照；数据集尚无已发布版本时返回 {@link Optional#empty()}
     */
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
            // 404 是「尚无已发布版本」的唯一合法空结果；其他状态必须上抛。
            return Optional.empty();
        }
        if (snapshot == null) {
            throw new IllegalStateException(
                    "ADS_PUBLISHED_DATASET_SNAPSHOT_EMPTY:" + datasetId);
        }
        if (!datasetId.equals(snapshot.datasetId())
                || snapshot.members().size() != snapshot.memberCount()) {
            // 控制面返回了别的数据集或成员数不一致：宁可失败也不消费不确定的输入。
            throw new IllegalStateException(
                    "ADS_PUBLISHED_DATASET_SNAPSHOT_MISMATCH:" + datasetId);
        }
        return Optional.of(snapshot);
    }

    /**
     * 列出 Dataset 全部已成功发布的版本标识。空列表表示尚无已发布版本。
     */
    public List<String> listPublishedVersionIds(String datasetId) {
        if (datasetId == null || datasetId.isBlank()) {
            throw new IllegalArgumentException("datasetId must not be blank");
        }
        PublishedDatasetVersionIdList body = restClient.get()
                .uri("/internal/datasets/{datasetId}/published-version-ids", datasetId)
                .retrieve()
                .body(PublishedDatasetVersionIdList.class);
        if (body == null || !datasetId.equals(body.datasetId())) {
            throw new IllegalStateException("ADS_PUBLISHED_DATASET_VERSION_ID_LIST_MISMATCH:" + datasetId);
        }
        return body.datasetVersionIds();
    }

    /**
     * 解析指定历史已发布版本。版本不存在返回 empty；未发布或 Manifest 不一致上抛。
     */
    public Optional<PublishedDatasetSnapshot> findPublished(String datasetId, String datasetVersionId) {
        if (datasetId == null || datasetId.isBlank()) {
            throw new IllegalArgumentException("datasetId must not be blank");
        }
        if (datasetVersionId == null || datasetVersionId.isBlank()) {
            throw new IllegalArgumentException("datasetVersionId must not be blank");
        }
        final PublishedDatasetSnapshot snapshot;
        try {
            snapshot = restClient.get()
                    .uri(uriBuilder -> uriBuilder
                            .path("/internal/datasets/{datasetId}/published-version")
                            .queryParam("datasetVersionId", datasetVersionId)
                            .build(datasetId))
                    .retrieve()
                    .body(PublishedDatasetSnapshot.class);
        } catch (HttpClientErrorException.NotFound notFound) {
            return Optional.empty();
        }
        if (snapshot == null
                || !datasetId.equals(snapshot.datasetId())
                || !datasetVersionId.equals(snapshot.datasetVersionId())
                || snapshot.members().size() != snapshot.memberCount()) {
            throw new IllegalStateException(
                    "ADS_PUBLISHED_DATASET_SNAPSHOT_MISMATCH:" + datasetId + "/" + datasetVersionId);
        }
        return Optional.of(snapshot);
    }
}
