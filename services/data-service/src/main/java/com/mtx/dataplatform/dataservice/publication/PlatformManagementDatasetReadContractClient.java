package com.mtx.dataplatform.dataservice.publication;

import com.mtx.dataplatform.contracts.DatasetReadContract;
import com.mtx.dataplatform.contracts.DatasetReadContractDigestCalculator;
import com.mtx.dataplatform.contracts.DatasetReadContractIdentity;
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
 * 防止路由错误、代理缓存错配或响应被替换后进入查询规划。不会请求 latest。</p>
 */
@Component
public class PlatformManagementDatasetReadContractClient {

    private final RestClient restClient;
    private final DatasetReadContractDigestCalculator digestCalculator =
            new DatasetReadContractDigestCalculator();

    @Autowired
    public PlatformManagementDatasetReadContractClient(
            @Value("${platform.integrations.platform-management.base-url:http://127.0.0.1:8083}")
            String baseUrl
    ) {
        this(RestClient.builder().baseUrl(baseUrl).build());
    }

    PlatformManagementDatasetReadContractClient(RestClient restClient) {
        this.restClient = Objects.requireNonNull(restClient, "restClient");
    }

    public DatasetReadContract resolveExact(DatasetReadContractIdentity identity) {
        Objects.requireNonNull(identity, "identity");
        final DatasetReadContract contract;
        try {
            contract = restClient.get()
                    .uri(uriBuilder -> uriBuilder
                            .path("/internal/datasets/{datasetId}/read-contract")
                            .queryParam("contractId", identity.contractId())
                            .queryParam("contractVersion", identity.contractVersion())
                            .queryParam("schemaVersion", identity.schemaVersion())
                            .queryParam("contractDigest", identity.contractDigest())
                            .build(identity.datasetId()))
                    .retrieve()
                    .body(DatasetReadContract.class);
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
