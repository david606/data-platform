package com.mtx.dataplatform.platformmanagement.publication.manifest;

import com.mtx.dataplatform.contracts.AcceptedExecutionResult;
import com.mtx.dataplatform.contracts.DatasetReadContract;
import com.mtx.dataplatform.contracts.DatasetReadContractDigestCalculator;
import com.mtx.dataplatform.contracts.DatasetReadContractIdentity;
import com.mtx.dataplatform.contracts.FieldDefinition;
import com.mtx.dataplatform.contracts.LogicalObjectDefinition;
import com.mtx.dataplatform.contracts.PhysicalMapping;
import com.mtx.dataplatform.contracts.QueryCapability;
import com.mtx.dataplatform.platformmanagement.metadata.DatasetReadContractRegistryService;
import com.mtx.dataplatform.platformmanagement.taskcontrol.TaskControlAcceptedExecutionResultClient;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * <pre>
 * Worker 输出到 Manifest Registration 的真实文件集成测试。
 * 用途：使用 Worker V2 文件协议写入临时文件，再由真实 LocalFileOutputManifestStore 读取并登记。
 * 1. 不依赖 Worker Runtime 模块，避免为测试引入生产模块依赖。
 * 2. Write Intent 与 Manifest Registration 均通过内部 HTTP 接口执行。
 * 3. Task Control 仅替身返回已接受的成功结果；文件系统、Resolver、Parser、登记服务和 MySQL 均为真实实现。
 * </pre>
 */
@ActiveProfiles("test")
@SpringBootTest(properties = {
        "spring.cloud.nacos.discovery.enabled=false",
        "platform.publication.manifest-registration.enabled=true"
})
@AutoConfigureMockMvc
class WorkerOutputManifestRegistrationIntegrationTest {

    private static final Path OUTPUT_ROOT = Path.of(
            System.getProperty("java.io.tmpdir"),
            "platform-worker-manifest-http-" + UUID.randomUUID()
    );
    private static final String SCHEMA_DIGEST = sha256(
            "worker-runtime-simulation-output/v1".getBytes(StandardCharsets.UTF_8)
    );

    @DynamicPropertySource
    static void outputRoot(DynamicPropertyRegistry registry) {
        registry.add("platform.publication.manifest-registration.local.root", OUTPUT_ROOT::toString);
    }

    @Autowired private MockMvc mockMvc;
    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private DatasetReadContractRegistryService contractRegistry;

    @MockitoBean
    private TaskControlAcceptedExecutionResultClient taskControlClient;

    private String writeIntentId;
    private String publicationId;
    private String datasetVersionId;
    private Path attemptDirectory;
    private String datasetId;
    private String taskId;
    private String attemptId;
    private String eventId;
    private String manifestRef;
    private String resultDigest;
    private String manifestDigest;
    private Path attemptDirectory;

    @BeforeEach
    void prepareWorkerOutputAndAcceptedResult() throws Exception {
        suffix = UUID.randomUUID().toString().replace("-", "");
        datasetId = "worker-manifest-" + suffix;
        taskId = "task-" + suffix;
        attemptId = "attempt-" + suffix;
        eventId = "event-" + suffix;
        manifestRef = "localmanifest://" + taskId + "/" + attemptId + "/1/3/manifest.json";
        attemptDirectory = OUTPUT_ROOT.resolve(taskId).resolve(attemptId).resolve("1").resolve("3");
        Files.createDirectories(attemptDirectory.resolve("objects"));

        byte[] outputBytes = """
                {"orders":[{"orderId":"order-001","amount":12.50}]}
                """.strip().getBytes(StandardCharsets.UTF_8);
        String contentDigest = sha256(outputBytes);
        String identity = taskId + "\n" + attemptId + "\n1\n3";
        resultDigest = sha256(("worker-execution-result/v1\n" + identity
                + "\nSUCCEEDED\n" + contentDigest).getBytes(StandardCharsets.UTF_8));

        byte[] manifestBytes = workerManifest(outputBytes.length, contentDigest).getBytes(StandardCharsets.UTF_8);
        manifestDigest = sha256(manifestBytes);
        Files.write(attemptDirectory.resolve("objects/output.json"), outputBytes);
        Files.write(attemptDirectory.resolve("manifest.json"), manifestBytes);

        when(taskControlClient.findAccepted(taskId, attemptId, 1L, eventId))
                .thenReturn(Optional.of(new AcceptedExecutionResult(
                        taskId, attemptId, 1L, eventId, "SUCCEEDED",
                        manifestRef, resultDigest, null, null,
                        LocalDateTime.of(2026, 12, 13, 9, 0)
                )));
    }

    @AfterEach
    void cleanFixtures() throws Exception {
        if (writeIntentId != null) {
            // 先解除 Intent 对选中验证运行的引用，再按验证结果、运行、Manifest 的外键依赖顺序清理。
            jdbcTemplate.update("""
                    UPDATE dataset_write_intent
                    SET selected_validation_run_id = NULL
                    WHERE write_intent_id = ?
                    """, writeIntentId);
            jdbcTemplate.update("""
                    DELETE FROM dataset_validation_rule_result
                    WHERE validation_run_id IN (
                        SELECT validation_run_id FROM dataset_validation_run WHERE write_intent_id = ?
                    )
                    """, writeIntentId);
            jdbcTemplate.update("DELETE FROM dataset_validation_run WHERE write_intent_id = ?", writeIntentId);
            jdbcTemplate.update("""
                    DELETE FROM dataset_publication_state_transition
                    WHERE (aggregate_type = 'POINTER' AND aggregate_id = ?)
                       OR (aggregate_type = 'PUBLICATION' AND aggregate_id = ?)
                       OR (aggregate_type = 'WRITE_INTENT' AND aggregate_id = ?)
                    """, datasetId, publicationId, writeIntentId);
            // Pointer 引用已发布版本和 Publication，先删除 Pointer，再删除发布记录与版本。
            jdbcTemplate.update("DELETE FROM dataset_published_pointer WHERE dataset_id = ?", datasetId);
            jdbcTemplate.update("DELETE FROM dataset_publication WHERE write_intent_id = ?", writeIntentId);
            jdbcTemplate.update("DELETE FROM dataset_version WHERE write_intent_id = ?", writeIntentId);
            jdbcTemplate.update("""
                    DELETE FROM dataset_manifest_object
                    WHERE manifest_id IN (
                        SELECT manifest_id FROM dataset_output_manifest WHERE write_intent_id = ?
                    )
                    """, writeIntentId);
            jdbcTemplate.update("DELETE FROM dataset_output_manifest WHERE write_intent_id = ?", writeIntentId);
            jdbcTemplate.update("DELETE FROM dataset_write_intent WHERE write_intent_id = ?", writeIntentId);
        }
        if (datasetId != null) {
            jdbcTemplate.update("DELETE FROM dataset_read_contract_version WHERE dataset_id = ?", datasetId);
            jdbcTemplate.update("DELETE FROM dataset_read_contract WHERE dataset_id = ?", datasetId);
        }
        if (Files.exists(OUTPUT_ROOT)) {
            try (var paths = Files.walk(OUTPUT_ROOT)) {
                for (Path path : paths.sorted(java.util.Comparator.reverseOrder()).toList()) {
                    Files.deleteIfExists(path);
                }
            }
        }
    }

    @Test
    void shouldCreateIntentAndRegisterManifestReadFromWorkerOutputFilesThroughHttp() throws Exception {
        String contractDigest = publishReadContract(datasetId);
        String createRequest = """
                {
                  "datasetId":"%s",
                  "taskId":"%s",
                  "attemptId":"%s",
                  "fencingToken":1,
                  "eventId":"%s",
                  "callerScope":"worker-output-integration-test",
                  "idempotencyKey":"intent-%s",
                  "pipelineId":"orders-pipeline",
                  "pipelineVersion":"v1",
                  "inputManifestRef":"input://integration/%s",
                  "inputManifestDigest":"%s",
                  "contractId":"orders-contract",
                  "contractVersion":"contract-v1",
                  "outputSchemaVersion":"orders-schema-v1",
                  "contractDigest":"%s",
                  "actorId":"integration-test"
                }
                """.formatted(datasetId, taskId, attemptId, eventId, suffix, suffix,
                "b".repeat(64), contractDigest);

        String response = mockMvc.perform(post("/internal/write-intents")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(createRequest))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("OPEN"))
                .andReturn().getResponse().getContentAsString();
        writeIntentId = tools.jackson.databind.json.JsonMapper.builder()
                .build().readTree(response).get("writeIntentId").textValue();

        String registrationRequest = """
                {"manifestRef":"%s","manifestDigest":"%s","actorId":"integration-test"}
                """.formatted(manifestRef, manifestDigest);
        mockMvc.perform(post("/internal/write-intents/{writeIntentId}/manifest", writeIntentId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(registrationRequest))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.manifestRef").value(manifestRef))
                .andExpect(jsonPath("$.manifestDigest").value(manifestDigest))
                .andExpect(jsonPath("$.memberCount").value(1))
                .andExpect(jsonPath("$.status").value("OUTPUT_REGISTERED"));

        assertThat(Files.readString(attemptDirectory.resolve("manifest.json"))).contains("local-worker-output-v1");
        assertThat(jdbcTemplate.queryForObject("""
                SELECT status FROM dataset_write_intent WHERE write_intent_id = ?
                """, String.class, writeIntentId)).isEqualTo("OUTPUT_REGISTERED");
        assertThat(jdbcTemplate.queryForObject("""
                SELECT COUNT(*) FROM dataset_output_manifest
                WHERE write_intent_id = ? AND manifest_digest = UNHEX(?)
                """, Integer.class, writeIntentId, manifestDigest)).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject("""
                SELECT COUNT(*) FROM dataset_manifest_object
                WHERE manifest_id = (
                    SELECT manifest_id FROM dataset_output_manifest WHERE write_intent_id = ?
                )
                  AND storage_engine = 'LOCAL_FILE'
                  AND storage_profile_id = 'local-worker-output-v1'
                  AND physical_locator = ?
                """, Integer.class, writeIntentId,
                "localobject://" + taskId + "/" + attemptId + "/1/3/objects/output.json")).isEqualTo(1);

        // 使用刚登记的真实 Worker 文件执行固定 POC Rule Set，验证不能只靠 Manifest 元数据放行。
        mockMvc.perform(post("/internal/write-intents/{writeIntentId}/validation", writeIntentId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"actorId":"worker-output-integration-test","correlationId":"%s"}
                                """.formatted(writeIntentId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.writeIntentId").value(writeIntentId))
                .andExpect(jsonPath("$.result").value("PASSED"))
                .andExpect(jsonPath("$.intentState").value("READY_TO_PUBLISH"));

        assertThat(jdbcTemplate.queryForObject("""
                SELECT status FROM dataset_write_intent WHERE write_intent_id = ?
                """, String.class, writeIntentId)).isEqualTo("READY_TO_PUBLISH");
        assertThat(jdbcTemplate.queryForObject("""
                SELECT COUNT(*) FROM dataset_validation_run
                WHERE write_intent_id = ? AND run_status = 'COMPLETED' AND result = 'PASSED'
                """, Integer.class, writeIntentId)).isEqualTo(1);

        // 继续通过真实内部 HTTP 接口准备并提交 Publication，不直接伪造 PREPARED 数据库夹具。
        String preparationResponse = mockMvc.perform(post(
                        "/internal/write-intents/{writeIntentId}/prepare-publication", writeIntentId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"actorId":"worker-output-integration-test"}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.writeIntentId").value(writeIntentId))
                .andExpect(jsonPath("$.status").value("PREPARED"))
                .andReturn().getResponse().getContentAsString();
        var jsonMapper = tools.jackson.databind.json.JsonMapper.builder().build();
        var preparation = jsonMapper.readTree(preparationResponse);
        publicationId = preparation.get("publicationId").textValue();
        datasetVersionId = preparation.get("datasetVersionId").textValue();

        mockMvc.perform(post("/internal/publications/{publicationId}/publish", publicationId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.publicationId").value(publicationId))
                .andExpect(jsonPath("$.datasetId").value(datasetId))
                .andExpect(jsonPath("$.datasetVersionId").value(datasetVersionId))
                .andExpect(jsonPath("$.pointerRevision").value(1));

        assertThat(jdbcTemplate.queryForObject("""
                SELECT current_dataset_version_id = ? AND current_publication_id = ?
                       AND pointer_revision = 1
                FROM dataset_published_pointer WHERE dataset_id = ?
                """, Boolean.class, datasetVersionId, publicationId, datasetId)).isTrue();
        assertThat(jdbcTemplate.queryForObject("""
                SELECT status = 'COMMITTED' FROM dataset_publication WHERE publication_id = ?
                """, Boolean.class, publicationId)).isTrue();
        assertThat(jdbcTemplate.queryForObject("""
                SELECT content_state = 'AVAILABLE' FROM dataset_version WHERE dataset_version_id = ?
                """, Boolean.class, datasetVersionId)).isTrue();
        assertThat(jdbcTemplate.queryForObject("""
                SELECT status = 'PUBLISHED' FROM dataset_write_intent WHERE write_intent_id = ?
                """, Boolean.class, writeIntentId)).isTrue();
    }

    private String publishReadContract(String dataset) {
        var field = new FieldDefinition("field.order-id", "orderNumber",
                FieldDefinition.LogicalType.STRING, false, null, null);
        var object = new LogicalObjectDefinition("orders", List.of(field),
                new PhysicalMapping("ods_order", "b".repeat(64), Map.of("field.order-id", "order_id")));
        var capability = new QueryCapability("orders", Map.of("field.order-id",
                new QueryCapability.FieldCapability(true, false, Set.of(QueryCapability.FilterOperator.EQUALS))));
        var compatibility = new DatasetReadContract.CompatibilityDeclaration("STRICT", "No implicit coercion in V1");
        var placeholder = new DatasetReadContractIdentity(
                dataset, "orders-contract", "contract-v1", "orders-schema-v1", "0".repeat(64));
        var draft = new DatasetReadContract(placeholder, DatasetReadContract.Status.DRAFT,
                DatasetReadContractDigestCalculator.PROFILE, List.of(object), List.of(capability), compatibility);
        String digest = new DatasetReadContractDigestCalculator().calculate(draft);
        var contract = new DatasetReadContract(new DatasetReadContractIdentity(
                dataset, "orders-contract", "contract-v1", "orders-schema-v1", digest),
                DatasetReadContract.Status.DRAFT, draft.digestProfile(), draft.logicalObjects(),
                draft.queryCapabilities(), draft.compatibility());
        contractRegistry.registerDraft(contract);
        contractRegistry.publish(contract.identity());
        return digest;
    }

    private String workerManifest(long byteSize, String contentDigest) {
        String identity = taskId + "\n" + attemptId + "\n1\n3";
        String manifestId = sha256(identity.getBytes(StandardCharsets.UTF_8)).substring(0, 32);
        return """
                {
                  "manifestId": "%s",
                  "manifestVersion": "2",
                  "taskId": "%s",
                  "attemptId": "%s",
                  "fencingToken": 1,
                  "claimGeneration": 3,
                  "members": [{
                    "objectKey": "output.json",
                    "logicalObjectId": "worker-output",
                    "objectKind": "OBJECT",
                    "storageEngine": "LOCAL_FILE",
                    "storageProfileId": "local-worker-output-v1",
                    "physicalLocator": "localobject://%s/%s/1/3/objects/output.json",
                    "physicalObjectVersion": "sha256:%s",
                    "schemaDigest": "%s",
                    "contentDigest": "%s",
                    "byteSize": %d
                  }]
                }
                """.formatted(manifestId, taskId, attemptId, taskId, attemptId,
                contentDigest, SCHEMA_DIGEST, contentDigest, byteSize);
    }
    private static String sha256(byte[] content) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
        } catch (java.security.NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }
}
