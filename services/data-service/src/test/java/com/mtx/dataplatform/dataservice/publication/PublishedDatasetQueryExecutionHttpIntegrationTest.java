package com.mtx.dataplatform.dataservice.publication;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.DatasetReadContract;
import com.mtx.dataplatform.contracts.DatasetReadContractDigestCalculator;
import com.mtx.dataplatform.contracts.DatasetReadContractIdentity;
import com.mtx.dataplatform.contracts.FieldDefinition;
import com.mtx.dataplatform.contracts.LogicalObjectDefinition;
import com.mtx.dataplatform.contracts.PhysicalMapping;
import com.mtx.dataplatform.contracts.PublishedDatasetSnapshot;
import com.mtx.dataplatform.contracts.QueryCapability;
import com.mtx.dataplatform.contracts.QueryDefinition;
import com.mtx.dataplatform.dataservice.queryexecution.QueryExecutionController;
import com.mtx.dataplatform.dataservice.queryexecution.QueryExecutionDeadline;
import com.mtx.dataplatform.dataservice.queryexecution.QueryCancellationContext;
import com.mtx.dataplatform.dataservice.queryexecution.QueryExecutionService;
import com.mtx.dataplatform.dataservice.queryexecution.reader.LocalFilePhysicalReader;
import com.mtx.dataplatform.dataservice.queryexecution.reader.PhysicalReaderRegistry;
import com.mtx.dataplatform.dataservice.queryexecution.reader.RoutedPhysicalReader;
import com.mtx.dataplatform.dataservice.queryexecution.reader.StorageProfileProperties;
import com.mtx.dataplatform.dataservice.queryregistry.QueryDefinitionRegistryRepository;
import com.mtx.dataplatform.dataservice.queryregistry.QueryDefinitionResolver;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.client.RestClient;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.HexFormat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.setup.MockMvcBuilders.standaloneSetup;

/**
 * 验证已发布数据集解析、持久化查询定义解析和查询 HTTP 执行之间的完整组合边界。
 *
 * <p>Query Definition Registry 使用隔离测试 MySQL；Published Snapshot 与 Read Contract
 * 通过真实 HTTP 客户端访问独立的模拟服务；查询控制器、执行服务、规划器和 Local File Reader
 * 使用生产实现。首个场景从临时 Worker 协议文件读取真实字节并核验摘要；Published Snapshot 与 Contract HTTP 仍为模拟服务。</p>
 */
@ActiveProfiles("test")
@SpringBootTest(properties = "spring.cloud.nacos.discovery.enabled=false")
class PublishedDatasetQueryExecutionHttpIntegrationTest {

    private static final String CONTRACT_ID = "orders-read";
    private static final String CONTRACT_VERSION = "contract-v1";
    private static final String SCHEMA_VERSION = "schema-v1";
    private static final String SCHEMA_DIGEST = "b".repeat(64);
    private static final String STORAGE_ENGINE = "MOCK";
    private static final String STORAGE_PROFILE_ID = "poc-mock";

    @Autowired
    private QueryDefinitionRegistryRepository registryRepository;

    @Autowired
    private QueryDefinitionResolver queryDefinitionResolver;

    @TempDir
    private Path localFileRoot;

    @Test
    void shouldExecutePersistedQueryAgainstContractBoundPublishedSnapshotOverHttp() throws Exception {
        String datasetId = "dataset." + UUID.randomUUID();
        DatasetReadContract contract = contract(datasetId);
        DatasetReadContractIdentity identity = contract.identity();
        QueryDefinition definition = definition(identity);

        registryRepository.register(definition);
        registryRepository.transitionLifecycle(datasetId, definition.queryId(), definition.queryVersion(),
                QueryDefinitionRegistryRepository.LifecycleStatus.PUBLISHED, 0);

        RestClient.Builder publicationBuilder = RestClient.builder().baseUrl("http://platform-management");
        MockRestServiceServer publicationServer = MockRestServiceServer.bindTo(publicationBuilder).build();
        PlatformManagementPublishedDatasetClient publicationClient =
                new PlatformManagementPublishedDatasetClient(publicationBuilder.build());

        RestClient.Builder contractBuilder = RestClient.builder().baseUrl("http://platform-management");
        MockRestServiceServer contractServer = MockRestServiceServer.bindTo(contractBuilder).build();
        PlatformManagementDatasetReadContractClient contractClient =
                new PlatformManagementDatasetReadContractClient(contractBuilder.build());

        byte[] outputBytes = """
                {\"rows\":[{\"order_id\":\"ORDER-HTTP-001\"}]}
                """.strip().getBytes(StandardCharsets.UTF_8);
        String contentDigest = sha256(outputBytes);
        String taskId = "task-" + UUID.randomUUID();
        String attemptId = "attempt-" + UUID.randomUUID();
        Path outputFile = localFileRoot.resolve(taskId).resolve(attemptId).resolve("7").resolve("1")
                .resolve("objects").resolve("output.json");
        Files.createDirectories(outputFile.getParent());
        Files.write(outputFile, outputBytes);
        String physicalLocator = "localobject://" + taskId + "/" + attemptId
                + "/7/1/objects/output.json";

        publicationServer.expect(requestTo(
                        "http://platform-management/internal/datasets/" + datasetId + "/published-version"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess(localSnapshotJson(datasetId, identity.contractDigest(),
                        physicalLocator, contentDigest, outputBytes.length), MediaType.APPLICATION_JSON));

        contractServer.expect(requestTo("http://platform-management/internal/datasets/" + datasetId
                        + "/read-contract?contractId=" + CONTRACT_ID
                        + "&contractVersion=" + CONTRACT_VERSION
                        + "&schemaVersion=" + SCHEMA_VERSION
                        + "&contractDigest=" + identity.contractDigest()))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess(new ObjectMapper().writeValueAsString(contract), MediaType.APPLICATION_JSON));

        PublishedDatasetReadResolutionService publicationResolver =
                new PublishedDatasetReadResolutionService(publicationClient, contractClient);

        LocalFilePhysicalReader localFileReader = new LocalFilePhysicalReader(
                localFileRoot.toString(), new ObjectMapper());
        PhysicalReaderRegistry readerRegistry = new PhysicalReaderRegistry(
                List.of(localFileReader),
                new StorageProfileProperties(List.of(
                        new StorageProfileProperties.Profile("LOCAL_FILE", "local-worker-output-v1"))));

        QueryExecutionService executionService = new QueryExecutionService(
                publicationResolver, queryDefinitionResolver, readerRegistry);
        MockMvc mockMvc = standaloneSetup(new QueryExecutionController(executionService)).build();

        mockMvc.perform(post("/internal/datasets/{datasetId}/queries/orders.search/versions/v1/execute", datasetId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "parameterValues": {},
                                  "filterTemplateIds": [],
                                  "sortTemplateIds": [],
                                  "pageNumber": 1,
                                  "pageSize": 10
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.queryId").value("orders.search"))
                .andExpect(jsonPath("$.queryVersion").value("v1"))
                .andExpect(jsonPath("$.datasetId").value(datasetId))
                .andExpect(jsonPath("$.datasetVersionId").value("dataset-version-7"))
                .andExpect(jsonPath("$.pointerRevision").value(7))
                .andExpect(jsonPath("$.rows.length()").value(1))
                .andExpect(jsonPath("$.rows[0]['field.order-id']").value("ORDER-HTTP-001"))
                .andExpect(jsonPath("$.totalRows").value(1));

        publicationServer.verify();
        contractServer.verify();
        assertThat(registryRepository.findExact(datasetId, definition.queryId(), definition.queryVersion()))
                .get()
                .extracting(QueryDefinitionRegistryRepository.StoredQueryDefinition::status)
                .isEqualTo(QueryDefinitionRegistryRepository.LifecycleStatus.PUBLISHED);
    }

    @Test
    void shouldRejectPersistedQueryBoundToDifferentContractBeforePhysicalRead() throws Exception {
        String datasetId = "dataset." + UUID.randomUUID();
        DatasetReadContract contract = contract(datasetId);
        DatasetReadContractIdentity publishedIdentity = contract.identity();
        DatasetReadContractIdentity staleIdentity = new DatasetReadContractIdentity(
                datasetId, CONTRACT_ID, CONTRACT_VERSION, SCHEMA_VERSION, "d".repeat(64));
        QueryDefinition staleDefinition = definition(staleIdentity);

        registryRepository.register(staleDefinition);
        registryRepository.transitionLifecycle(datasetId, staleDefinition.queryId(), staleDefinition.queryVersion(),
                QueryDefinitionRegistryRepository.LifecycleStatus.PUBLISHED, 0);

        RestClient.Builder publicationBuilder = RestClient.builder().baseUrl("http://platform-management");
        MockRestServiceServer publicationServer = MockRestServiceServer.bindTo(publicationBuilder).build();
        PlatformManagementPublishedDatasetClient publicationClient =
                new PlatformManagementPublishedDatasetClient(publicationBuilder.build());

        RestClient.Builder contractBuilder = RestClient.builder().baseUrl("http://platform-management");
        MockRestServiceServer contractServer = MockRestServiceServer.bindTo(contractBuilder).build();
        PlatformManagementDatasetReadContractClient contractClient =
                new PlatformManagementDatasetReadContractClient(contractBuilder.build());

        publicationServer.expect(requestTo(
                        "http://platform-management/internal/datasets/" + datasetId + "/published-version"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess(
                        snapshotJson(datasetId, publishedIdentity.contractDigest()), MediaType.APPLICATION_JSON));

        contractServer.expect(requestTo("http://platform-management/internal/datasets/" + datasetId
                        + "/read-contract?contractId=" + CONTRACT_ID
                        + "&contractVersion=" + CONTRACT_VERSION
                        + "&schemaVersion=" + SCHEMA_VERSION
                        + "&contractDigest=" + publishedIdentity.contractDigest()))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess(new ObjectMapper().writeValueAsString(contract), MediaType.APPLICATION_JSON));

        PublishedDatasetReadResolutionService publicationResolver =
                new PublishedDatasetReadResolutionService(publicationClient, contractClient);
        java.util.concurrent.atomic.AtomicInteger physicalReadCount =
                new java.util.concurrent.atomic.AtomicInteger();
        RoutedPhysicalReader routedReader = new RoutedPhysicalReader() {
            @Override
            public String storageEngine() {
                return STORAGE_ENGINE;
            }

            @Override
            public String storageProfileId() {
                return STORAGE_PROFILE_ID;
            }

            @Override
            public com.mtx.dataplatform.dataservice.queryexecution.reader.PhysicalReadResult read(
                    com.mtx.dataplatform.dataservice.queryexecution.QueryPlanner.LogicalQueryPlan plan,
                    QueryExecutionDeadline deadline,
                    QueryCancellationContext cancellationContext
            ) {
                physicalReadCount.incrementAndGet();
                return new com.mtx.dataplatform.dataservice.queryexecution.reader.PhysicalReadResult(List.of(), 0);
            }
        };
        PhysicalReaderRegistry readerRegistry = new PhysicalReaderRegistry(
                List.of(routedReader),
                new StorageProfileProperties(List.of(
                        new StorageProfileProperties.Profile(STORAGE_ENGINE, STORAGE_PROFILE_ID))));

        QueryExecutionService executionService = new QueryExecutionService(
                publicationResolver, queryDefinitionResolver, readerRegistry);
        MockMvc mockMvc = standaloneSetup(new QueryExecutionController(executionService)).build();

        mockMvc.perform(post("/internal/datasets/{datasetId}/queries/orders.search/versions/v1/execute", datasetId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "parameterValues": {},
                                  "filterTemplateIds": [],
                                  "sortTemplateIds": [],
                                  "pageNumber": 1,
                                  "pageSize": 10
                                }
                                """))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("PUBLISHED_CONTRACT_BINDING_CONFLICT"));

        publicationServer.verify();
        contractServer.verify();
        assertThat(physicalReadCount).hasValue(0);
        assertThat(registryRepository.findExact(datasetId, staleDefinition.queryId(), staleDefinition.queryVersion()))
                .get()
                .extracting(QueryDefinitionRegistryRepository.StoredQueryDefinition::status)
                .isEqualTo(QueryDefinitionRegistryRepository.LifecycleStatus.PUBLISHED);
    }

    private static DatasetReadContract contract(String datasetId) {
        DatasetReadContractIdentity placeholder = new DatasetReadContractIdentity(
                datasetId, CONTRACT_ID, CONTRACT_VERSION, SCHEMA_VERSION, "a".repeat(64));
        FieldDefinition field = new FieldDefinition(
                "field.order-id", "orderId", FieldDefinition.LogicalType.STRING, false, null, null);
        LogicalObjectDefinition object = new LogicalObjectDefinition(
                "orders", List.of(field),
                new PhysicalMapping("ods_order", SCHEMA_DIGEST, Map.of("field.order-id", "order_id")));
        QueryCapability capability = new QueryCapability("orders", Map.of(
                "field.order-id", new QueryCapability.FieldCapability(true, false, Set.of())));
        DatasetReadContract draft = new DatasetReadContract(
                placeholder, DatasetReadContract.Status.PUBLISHED,
                DatasetReadContractDigestCalculator.PROFILE, List.of(object), List.of(capability),
                new DatasetReadContract.CompatibilityDeclaration("STRICT", "V1 不执行隐式类型转换"));
        String digest = new DatasetReadContractDigestCalculator().calculate(draft);
        DatasetReadContractIdentity identity = new DatasetReadContractIdentity(
                datasetId, CONTRACT_ID, CONTRACT_VERSION, SCHEMA_VERSION, digest);
        return new DatasetReadContract(identity, DatasetReadContract.Status.PUBLISHED,
                draft.digestProfile(), draft.logicalObjects(), draft.queryCapabilities(), draft.compatibility());
    }

    private static QueryDefinition definition(DatasetReadContractIdentity identity) {
        return new QueryDefinition(
                "orders.search", "v1", identity, "orders",
                List.of("field.order-id"), List.of(), List.of(), List.of(),
                new QueryDefinition.PagePolicy(10, 100),
                new QueryDefinition.ExecutionLimits(100, 3000, 0, 0));
    }

    private static String localSnapshotJson(
            String datasetId, String contractDigest, String physicalLocator, String contentDigest, int byteSize
    ) {
        return snapshotJson(datasetId, contractDigest)
                .replace("mock://orders/" + datasetId, physicalLocator)
                .replace("\"objectKind\":\"TABLE\"", "\"objectKind\":\"OBJECT\"")
                .replace("\"physicalObjectVersion\":\"object-v7\"",
                        "\"physicalObjectVersion\":\"sha256:" + contentDigest + "\"")
                .replace("\"contentDigest\":null", "\"contentDigest\":\"" + contentDigest + "\"")
                .replace("\"byteSize\":1200", "\"byteSize\":" + byteSize)
                .replace("\"storageEngine\":\"MOCK\"", "\"storageEngine\":\"LOCAL_FILE\"")
                .replace("\"storageProfileId\":\"poc-mock\"",
                        "\"storageProfileId\":\"local-worker-output-v1\"");
    }

    private static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (java.security.NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }

    private static String snapshotJson(String datasetId, String contractDigest) {
        return """
                {
                  "datasetId":"%s",
                  "datasetVersionId":"dataset-version-7",
                  "datasetVersion":"v7",
                  "publicationId":"publication-7",
                  "publicationType":"PUBLISH",
                  "pointerRevision":7,
                  "manifestId":"manifest-7",
                  "manifestDigest":"%s",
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
                    "physicalLocator":"mock://orders/%s",
                    "physicalObjectVersion":"object-v7",
                    "schemaDigest":"%s",
                    "contentDigest":null,
                    "rowCount":12,
                    "byteSize":1200,
                    "storageEngine":"%s",
                    "storageProfileId":"%s"
                  }]
                }
                """.formatted(datasetId, "c".repeat(64), contractDigest, datasetId,
                SCHEMA_DIGEST, STORAGE_ENGINE, STORAGE_PROFILE_ID);
    }
}
