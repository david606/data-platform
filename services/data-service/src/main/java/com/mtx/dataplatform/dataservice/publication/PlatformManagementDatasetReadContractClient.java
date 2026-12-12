package com.mtx.dataplatform.dataservice.publication;

import com.mtx.dataplatform.contracts.DatasetReadContract;
import com.mtx.dataplatform.contracts.DatasetReadContractDigestCalculator;
import com.mtx.dataplatform.contracts.DatasetReadContractIdentity;
import com.mtx.dataplatform.dataservice.queryexecution.QueryExecutionDeadline;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;

import java.util.Objects;

/**
 * Data Service 的 Metadata Registry 只读客户端。
 *
 * <p>每次请求都携带完整 Contract Identity；客户端再次核对响应身份和语义 Digest，
 * 防止路由错误、代理缓存错配或响应被替换后进入查询规划。不会请求 latest。
 * HTTP 404 仍是精确 Contract 不存在，不归类为执行超时，也不同于 Dataset 未发布。</p>
 *
 * <p>查询执行路径传入与 Published Snapshot 请求相同的 Deadline 实例。
 * 本次请求使用调用当时的剩余预算设置 JDK 连接超时和读取超时；预算耗尽时不发起 HTTP。
 * 只有该预算触发的 HTTP 超时才归类为执行超时。测试注入的 RestClient 不替换请求工厂。</p>
 */
@Component
public class PlatformManagementDatasetReadContractClient {

    private final DeadlineBoundPublicationCaller caller;
    private final DatasetReadContractDigestCalculator digestCalculator =
            new DatasetReadContractDigestCalculator();

    @Autowired
    public PlatformManagementDatasetReadContractClient(
            @Value("${platform.integrations.platform-management.base-url:http://127.0.0.1:8083}")
            String baseUrl
    ) {
        this(DeadlineBoundPublicationCaller.forBaseUrl(baseUrl, new JdkPublicationHttpTransport()));
    }

    /** 测试注入已绑定 MockRestServiceServer 的 RestClient，不替换其请求工厂。 */
    PlatformManagementDatasetReadContractClient(RestClient restClient) {
        this(DeadlineBoundPublicationCaller.forInjectedClient(restClient));
    }

    /** 测试或生产替换传输层，用于观察剩余预算或接入 JDK 超时实现。 */
    PlatformManagementDatasetReadContractClient(String baseUrl, PublicationHttpTransport transport) {
        this(DeadlineBoundPublicationCaller.forBaseUrl(baseUrl, transport));
    }

    private PlatformManagementDatasetReadContractClient(DeadlineBoundPublicationCaller caller) {
        this.caller = Objects.requireNonNull(caller, "caller");
    }

    public DatasetReadContract resolveExact(DatasetReadContractIdentity identity) {
        return resolveExact(identity, null);
    }

    /**
     * 按给定 Deadline 的当前剩余预算精确解析 Contract。
     * {@code deadline} 为 null 时不套用查询执行预算。
     */
    public DatasetReadContract resolveExact(
            DatasetReadContractIdentity identity,
            QueryExecutionDeadline deadline
    ) {
        Objects.requireNonNull(identity, "identity");
        final DatasetReadContract contract;
        try {
            contract = caller.invoke(deadline, restClient -> restClient.get()
                    .uri(uriBuilder -> uriBuilder
                            .path("/internal/datasets/{datasetId}/read-contract")
                            .queryParam("contractId", identity.contractId())
                            .queryParam("contractVersion", identity.contractVersion())
                            .queryParam("schemaVersion", identity.schemaVersion())
                            .queryParam("contractDigest", identity.contractDigest())
                            .build(identity.datasetId()))
                    .retrieve()
                    .body(DatasetReadContract.class));
        } catch (HttpClientErrorException.NotFound notFound) {
            throw new DatasetReadContractNotFoundException(identity, notFound);
        }

        if (contract == null) {
            throw new IllegalStateException("Platform Management returned an empty Dataset Read Contract");
        }
        if (!identity.equals(contract.identity())) {
            throw new IllegalStateException("Platform Management returned a different Dataset Read Contract identity");
        }
        String calculatedDigest = digestCalculator.calculate(contract);
        if (!identity.contractDigest().equals(calculatedDigest)) {
            throw new IllegalStateException("Platform Management returned a Dataset Read Contract with an invalid digest");
        }
        return contract;
    }

    public static class DatasetReadContractNotFoundException extends RuntimeException {
        public DatasetReadContractNotFoundException(DatasetReadContractIdentity identity, Throwable cause) {
            super("Exact Dataset Read Contract was not found: " + identity, cause);
        }
    }
}
