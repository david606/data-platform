package com.mtx.dataplatform.dataservice.publication;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.DatasetReadContract;
import com.mtx.dataplatform.contracts.DatasetReadContractDigestCalculator;
import com.mtx.dataplatform.contracts.DatasetReadContractIdentity;
import com.mtx.dataplatform.contracts.FieldDefinition;
import com.mtx.dataplatform.contracts.LogicalObjectDefinition;
import com.mtx.dataplatform.contracts.PhysicalMapping;
import com.mtx.dataplatform.contracts.QueryCapability;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

/**
 * 验证 Published Snapshot 与 Dataset Read Contract 经真实 HTTP 客户端组合解析后的绑定结果。
 *
 * <p>两个远程服务分别由独立的 HTTP 测试服务器模拟；客户端、身份校验、Digest 校验和
 * Manifest 成员绑定逻辑均使用生产实现。本测试不连接控制面数据库，也不执行物理存储读取。</p>
 */
class PublishedDatasetReadResolutionHttpIntegrationTest {

    private static final String DATASET_ID = "orders";
    private static final String CONTRACT_ID = "orders-read";
    private static final String CONTRACT_VERSION = "contract-v1";
    private static final String SCHEMA_VERSION = "schema-v1";
    private static final String SCHEMA_DIGEST =
            "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb";

    @Test
    void shouldBindSnapshotToContractResolvedThroughBothInternalHttpApis() throws Exception {
        DatasetReadContract contract = contract();
        DatasetReadContractIdentity identity = contract.identity();

        RestClient.Builder publicationBuilder = RestClient.builder().baseUrl("http://platform-management");
        MockRestServiceServer publicationServer = MockRestServiceServer.bindTo(publicationBuilder).build();
        PlatformManagementPublishedDatasetClient publicationClient =
                new PlatformManagementPublishedDatasetClient(publicationBuilder.build());

        RestClient.Builder contractBuilder = RestClient.builder().baseUrl("http://platform-management");
        MockRestServiceServer contractServer = MockRestServiceServer.bindTo(contractBuilder).build();
        PlatformManagementDatasetReadContractClient contractClient =
                new PlatformManagementDatasetReadContractClient(contractBuilder.build());

        publicationServer.expect(requestTo(
                        "http://platform-management/internal/datasets/orders/published-version"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess(snapshotJson(identity.contractDigest()), APPLICATION_JSON));

        contractServer.expect(requestTo("http://platform-management/internal/datasets/orders/read-contract"
                        + "?contractId=orders-read&contractVersion=contract-v1&schemaVersion=schema-v1"
                        + "&contractDigest=" + identity.contractDigest()))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess(new ObjectMapper().writeValueAsString(contract), APPLICATION_JSON));

        PublishedDatasetReadResolutionService service =
                new PublishedDatasetReadResolutionService(publicationClient, contractClient);
        ResolvedDatasetReadContext context = service.resolveContext(DATASET_ID);

        publicationServer.verify();
        contractServer.verify();

        assertThat(context.snapshot().datasetId()).isEqualTo(DATASET_ID);
        assertThat(context.snapshot().pointerRevision()).isEqualTo(7L);
        assertThat(context.snapshot().members()).hasSize(1);
        assertThat(context.contractIdentity()).isEqualTo(identity);
        assertThat(context.contract()).isEqualTo(contract);
    }

    private static DatasetReadContract contract() {
        DatasetReadContractIdentity placeholder = new DatasetReadContractIdentity(
                DATASET_ID, CONTRACT_ID, CONTRACT_VERSION, SCHEMA_VERSION, "a".repeat(64));
        FieldDefinition field = new FieldDefinition(
                "field.order-id", "orderId", FieldDefinition.LogicalType.STRING, false, null, null);
        LogicalObjectDefinition object = new LogicalObjectDefinition(
                "orders", List.of(field),
                new PhysicalMapping("ods_order", SCHEMA_DIGEST, Map.of("field.order-id", "order_id")));
        QueryCapability capability = new QueryCapability("orders", Map.of(
                "field.order-id", new QueryCapability.FieldCapability(true, false,
                        Set.of(QueryCapability.FilterOperator.EQUALS))));
        DatasetReadContract draft = new DatasetReadContract(
                placeholder, DatasetReadContract.Status.PUBLISHED,
                DatasetReadContractDigestCalculator.PROFILE, List.of(object), List.of(capability),
                new DatasetReadContract.CompatibilityDeclaration("STRICT", "V1 不执行隐式类型转换"));
        String digest = new DatasetReadContractDigestCalculator().calculate(draft);
        DatasetReadContractIdentity identity = new DatasetReadContractIdentity(
                DATASET_ID, CONTRACT_ID, CONTRACT_VERSION, SCHEMA_VERSION, digest);
        return new DatasetReadContract(identity, DatasetReadContract.Status.PUBLISHED,
                draft.digestProfile(), draft.logicalObjects(), draft.queryCapabilities(), draft.compatibility());
    }

    private static String snapshotJson(String contractDigest) {
        return """
                {
                  "datasetId":"orders",
                  "datasetVersionId":"dataset-version-7",
                  "datasetVersion":"v7",
                  "publicationId":"publication-7",
                  "publicationType":"PUBLISH",
                  "pointerRevision":7,
                  "manifestId":"manifest-7",
                  "manifestDigest":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
                  "manifestSchemaVersion":"1",
                  "claimGeneration":4,
                  "schemaVersion":"schema-v1",
                  "contractId":"orders-read",
                  "contractVersion":"contract-v1",
                  "contractDigest":"%s",
                  "memberCount":1,
                  "publishedAt":"2026-12-12T08:00:00",
                  "members":[{
                    "objectKey":"part-7",
                    "logicalObjectId":"orders",
                    "objectKind":"TABLE",
                    "physicalLocator":"mock://orders/part-7",
                    "physicalObjectVersion":"object-v7",
                    "schemaDigest":"%s",
                    "contentDigest":null,
                    "rowCount":12,
                    "byteSize":1200
                  }]
                }
                """.formatted(contractDigest, SCHEMA_DIGEST);
    }
}
