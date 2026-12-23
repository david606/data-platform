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
        return findPublished(datasetId, null, deadline);
    }

    /**
     * 解析已发布快照。
     *
     * <p>{@code datasetVersionId} 为 null 时请求不变，仍解析 Published Pointer 当前版本，
     * 保持既有默认查询行为与既有 404 语义。显式指定版本时追加 {@code datasetVersionId}
     * 查询参数，只接受该历史已发布版本；版本不存在返回空，未发布/跨数据集/缺 Manifest
     * 由 Platform Management 以 404/409 明确拒绝，本方法不把任何拒绝回退为当前版本。</p>
     */
    public Optional<PublishedDatasetSnapshot> findPublished(
            String datasetId,
            String datasetVersionId,
            QueryExecutionDeadline deadline
    ) {
        if (datasetId == null || datasetId.isBlank()) {
            throw new IllegalArgumentException("datasetId must not be blank");
        }
        if (datasetVersionId != null && datasetVersionId.isBlank()) {
            throw new IllegalArgumentException("datasetVersionId must not be blank when provided");
        }
        final PublishedDatasetSnapshot snapshot;
        try {
            snapshot = caller.invoke(deadline, restClient -> {
                var request = restClient.get();
                var uri = datasetVersionId == null
                        ? request.uri("/internal/datasets/{datasetId}/published-version", datasetId)
                        : request.uri(uriBuilder -> uriBuilder
                                .path("/internal/datasets/{datasetId}/published-version")
                                .queryParam("datasetVersionId", datasetVersionId)
                                .build(datasetId));
                return uri.retrieve().body(PublishedDatasetSnapshot.class);
            });
        } catch (HttpClientErrorException.NotFound notFound) {
            return Optional.empty();
        } catch (HttpClientErrorException.Conflict conflict) {
            // 只有显式版本请求会得到 409：版本未被接受为已发布版本，或 Manifest 证据不一致。
            // 该拒绝必须上抛，不能回退为当前 Pointer 版本。
            if (datasetVersionId == null) {
                throw conflict;
            }
            throw new DatasetVersionRejectedException(
                    datasetId, datasetVersionId, platformErrorCode(conflict), conflict);
        }
        if (snapshot == null) {
            throw new IllegalStateException("Platform Management returned an empty Published Dataset snapshot");
        }
        if (!datasetId.equals(snapshot.datasetId()) || snapshot.members().size() != snapshot.memberCount()) {
            throw new IllegalStateException("Platform Management Published Dataset snapshot does not match the request");
        }
        // 显式版本请求必须返回被请求的那个版本，否则视为控制面不一致而不是静默接受其他版本。
        if (datasetVersionId != null && !datasetVersionId.equals(snapshot.datasetVersionId())) {
            throw new IllegalStateException(
                    "Platform Management returned a different Dataset Version than requested");
        }
        return Optional.of(snapshot);
    }

    /**
     * Platform Management 明确拒绝该 Dataset Version 作为可查询的已发布版本。
     *
     * <p>包含「尚未成功发布」和「已发布但 Manifest 证据不一致」两类 409 拒绝。
     * 调用方必须把该拒绝作为失败返回，不得回退到当前 Published Pointer 版本。</p>
     */
    public static class DatasetVersionRejectedException extends RuntimeException {
        private final String datasetVersionId;
        private final String platformErrorCode;

        public DatasetVersionRejectedException(
                String datasetId, String datasetVersionId, String platformErrorCode, Throwable cause) {
            super("Platform Management rejected Dataset Version as not queryable: "
                    + datasetId + "/" + datasetVersionId
                    + (platformErrorCode == null ? "" : " (" + platformErrorCode + ")"), cause);
            this.datasetVersionId = datasetVersionId;
            this.platformErrorCode = platformErrorCode;
        }

        public String datasetVersionId() {
            return datasetVersionId;
        }

        /** Platform Management 返回的错误码；无法解析时为 {@code null}。 */
        public String platformErrorCode() {
            return platformErrorCode;
        }
    }

    /**
     * 从 Platform Management 的错误响应体中提取 {@code code}，只用于诊断与错误分类。
     * 响应体不是预期结构时返回 {@code null}，不影响拒绝语义本身。
     */
    private static String platformErrorCode(HttpClientErrorException.Conflict conflict) {
        try {
            var body = conflict.getResponseBodyAs(PlatformErrorBody.class);
            return body == null ? null : body.code();
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    /** Platform Management 内部错误响应体的最小映射。 */
    record PlatformErrorBody(String code, String message) { }
}
