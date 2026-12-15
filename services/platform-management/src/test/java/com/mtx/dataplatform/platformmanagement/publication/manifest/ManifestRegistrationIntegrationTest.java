package com.mtx.dataplatform.platformmanagement.publication.manifest;

import com.mtx.dataplatform.contracts.AcceptedExecutionResult;
import com.mtx.dataplatform.platformmanagement.metadata.DatasetReadContractRegistryService;
import com.mtx.dataplatform.platformmanagement.publication.WriteIntentService;
import com.mtx.dataplatform.platformmanagement.publication.manifest.OutputManifestResolver.ResolvedOutputManifest;
import com.mtx.dataplatform.platformmanagement.taskcontrol.TaskControlAcceptedExecutionResultClient;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDateTime;
import java.util.HexFormat;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * <pre>
 * Output Manifest 登记集成测试
 * 用途：验证 Accepted Result 预检、原始正文摘要、Manifest/成员持久化、状态审计和不可变幂等语义。
 * 1. 使用真实 MySQL/Flyway 表结构，Task Control、Resolver 和物理定位策略通过测试替身隔离。
 * 2. 验证远程预检失败或摘要错误时不留下部分登记。
 * 3. 验证同一正文重试幂等，不同正文不能覆盖已登记 Manifest。
 * 4. HTTP 冲突用例复用本类 Spring Boot 测试上下文，用 MockMvc 验证 Controller 映射，不另建 Web 环境。
 * </pre>
 */
@ActiveProfiles("test")
@SpringBootTest(properties = {
        "spring.cloud.nacos.discovery.enabled=false",
        "platform.publication.manifest-registration.enabled=true",
        "platform.publication.manifest-registration.local.root=/tmp/data-platform-manifest-registration-test"
})
class ManifestRegistrationIntegrationTest {

    private static final String WORKER_DIGEST =
            "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";

    @Autowired
    private WriteIntentService writeIntentService;

    @Autowired
    private ManifestRegistrationService registrationService;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private WebApplicationContext webApplicationContext;

    @MockitoBean
    private TaskControlAcceptedExecutionResultClient taskControlClient;

    // Manifest tests isolate registry behavior; exact binding is covered by WriteIntentServiceIntegrationTest.
    @MockitoBean
    private DatasetReadContractRegistryService contractRegistry;

    @MockitoBean
    private OutputManifestResolver manifestResolver;

    @MockitoBean
    private AttemptPhysicalLocatorValidator physicalLocatorValidator;

    private String datasetId;
    private String manifestRef;
    private WriteIntentService.CreateWriteIntentCommand intentCommand;
    private String writeIntentId;
    private String body;

    @BeforeEach
    void prepareIntent() {
        datasetId = "manifest-" + UUID.randomUUID().toString().replace("-", "");
        manifestRef = "manifest://worker/output/" + datasetId;
        intentCommand = new WriteIntentService.CreateWriteIntentCommand(
                datasetId,
                "task-" + datasetId,
                "attempt-" + datasetId,
                1,
                "event-" + datasetId,
                "manifest-integration-test",
                "intent-key-" + datasetId,
                "orders-pipeline",
                "pipeline-v1",
                "manifest://input/" + datasetId,
                "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb",
                "orders-contract",
                "contract-v1",
                "orders-schema-v1",
                "c".repeat(64),
                "manifest-integration-test"
        );

        when(taskControlClient.findAccepted(
                intentCommand.taskId(), intentCommand.attemptId(),
                intentCommand.fencingToken(), intentCommand.eventId()
        )).thenReturn(Optional.of(acceptedResult("SUCCEEDED")));

        writeIntentId = writeIntentService.create(intentCommand).writeIntentId();
        body = manifestBody("manifest-" + datasetId, "orders-v1");
        when(taskControlClient.findAccepted(
                intentCommand.taskId(), intentCommand.attemptId(),
                intentCommand.fencingToken(), intentCommand.eventId()
        )).thenReturn(Optional.of(acceptedResult("SUCCEEDED")));
        when(physicalLocatorValidator.isAllowedForAttempt(
                org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.eq(intentCommand.taskId()),
                org.mockito.ArgumentMatchers.eq(intentCommand.attemptId()),
                org.mockito.ArgumentMatchers.eq(intentCommand.fencingToken()),
                org.mockito.ArgumentMatchers.isNull()
        )).thenReturn(true);
        when(manifestResolver.resolve(manifestRef)).thenReturn(
                new ResolvedOutputManifest(body.getBytes(StandardCharsets.UTF_8), "generation-17")
        );
    }

    @AfterEach
    void cleanFixtures() {
        if (writeIntentId == null) {
            return;
        }
        jdbcTemplate.update("""
                DELETE FROM dataset_publication_state_transition
                WHERE aggregate_type = 'WRITE_INTENT' AND aggregate_id = ?
                """, writeIntentId);
        jdbcTemplate.update("""
                DELETE FROM dataset_manifest_object
                WHERE manifest_id IN (
                    SELECT manifest_id FROM dataset_output_manifest WHERE write_intent_id = ?
                )
                """, writeIntentId);
        jdbcTemplate.update("DELETE FROM dataset_output_manifest WHERE write_intent_id = ?", writeIntentId);
        jdbcTemplate.update("DELETE FROM dataset_published_pointer WHERE dataset_id = ?", datasetId);
        jdbcTemplate.update("DELETE FROM dataset_write_intent WHERE write_intent_id = ?", writeIntentId);
    }

    @Test
    void shouldRegisterManifestAndReturnSameRecordForIdenticalRetry() {
        String digest = sha256(body);
        ManifestRegistrationService.RegisterManifestCommand command =
                registrationCommand(digest);

        ManifestRegistrationService.ManifestRegistrationResult first =
                registrationService.register(command);
        ManifestRegistrationService.ManifestRegistrationResult repeated =
                registrationService.register(command);

        assertThat(repeated).isEqualTo(first);
        assertThat(first.status()).isEqualTo("OUTPUT_REGISTERED");
        assertThat(first.memberCount()).isEqualTo(1);
        assertThat(first.storageObjectVersion()).isEqualTo("generation-17");
        assertThat(jdbcTemplate.queryForObject("""
                SELECT COUNT(*) FROM dataset_output_manifest
                WHERE write_intent_id = ? AND manifest_digest = UNHEX(?)
                  AND storage_object_version = 'generation-17'
                """, Integer.class, writeIntentId, digest)).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject("""
                SELECT COUNT(*) FROM dataset_manifest_object
                WHERE manifest_id = ? AND object_key = 'orders'
                  AND object_kind = 'TABLE'
                """, Integer.class, first.manifestId())).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject("""
                SELECT storage_engine FROM dataset_manifest_object WHERE manifest_id = ?
                """, String.class, first.manifestId())).isEqualTo("DORIS");
        assertThat(jdbcTemplate.queryForObject("""
                SELECT storage_profile_id FROM dataset_manifest_object WHERE manifest_id = ?
                """, String.class, first.manifestId())).isEqualTo("doris-poc");
        assertThat(jdbcTemplate.queryForObject("""
                SELECT status FROM dataset_write_intent WHERE write_intent_id = ?
                """, String.class, writeIntentId)).isEqualTo("OUTPUT_REGISTERED");
        assertThat(jdbcTemplate.queryForObject("""
                SELECT COUNT(*) FROM dataset_publication_state_transition
                WHERE aggregate_type = 'WRITE_INTENT' AND aggregate_id = ?
                  AND from_state = 'OPEN' AND to_state = 'OUTPUT_REGISTERED'
                  AND reason_code = 'OUTPUT_MANIFEST_REGISTERED'
                """, Integer.class, writeIntentId)).isEqualTo(1);
    }

    @Test
    void shouldPersistResolverBoundClaimGenerationForValidationSnapshot() {
        String generationBody = body
                .replace("\"fencingToken\": 1,", "\"fencingToken\": 1,\n  \"claimGeneration\": 3,")
                .replace("teststore://" + intentCommand.taskId() + "/" + intentCommand.attemptId() + "/1/orders",
                        "teststore://" + intentCommand.taskId() + "/" + intentCommand.attemptId() + "/1/3/orders");
        when(physicalLocatorValidator.isAllowedForAttempt(
                org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.eq(intentCommand.taskId()),
                org.mockito.ArgumentMatchers.eq(intentCommand.attemptId()),
                org.mockito.ArgumentMatchers.eq(intentCommand.fencingToken()),
                org.mockito.ArgumentMatchers.eq(3L)
        )).thenReturn(true);
        when(manifestResolver.resolve(manifestRef)).thenReturn(new ResolvedOutputManifest(
                generationBody.getBytes(StandardCharsets.UTF_8), "generation-17", 3L
        ));
        ManifestRegistrationService.RegisterManifestCommand command = registrationCommand(sha256(generationBody));

        ManifestRegistrationService.ManifestRegistrationResult first = registrationService.register(command);
        ManifestRegistrationService.ManifestRegistrationResult repeated = registrationService.register(command);

        assertThat(repeated).isEqualTo(first);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT claim_generation FROM dataset_output_manifest WHERE write_intent_id = ?",
                Long.class, writeIntentId
        )).isEqualTo(3L);
    }

    @Test
    void shouldRejectManifestBodyGenerationDifferentFromResolvedManifestReference() {
        String generationThreeBody = body
                .replace("\"fencingToken\": 1,", "\"fencingToken\": 1,\n  \"claimGeneration\": 3,")
                .replace("teststore://" + intentCommand.taskId() + "/" + intentCommand.attemptId() + "/1/orders",
                        "teststore://" + intentCommand.taskId() + "/" + intentCommand.attemptId() + "/1/3/orders");
        when(manifestResolver.resolve(manifestRef)).thenReturn(
                new ResolvedOutputManifest(
                        generationThreeBody.getBytes(StandardCharsets.UTF_8), "generation-17", 4L
                )
        );

        assertThatThrownBy(() -> registrationService.register(registrationCommand(sha256(generationThreeBody))))
                .isInstanceOf(OutputManifestParser.OutputManifestIdentityMismatchException.class);

        assertThat(jdbcTemplate.queryForObject("""
                SELECT COUNT(*) FROM dataset_output_manifest WHERE write_intent_id = ?
                """, Integer.class, writeIntentId)).isZero();
        assertThat(jdbcTemplate.queryForObject("""
                SELECT status FROM dataset_write_intent WHERE write_intent_id = ?
                """, String.class, writeIntentId)).isEqualTo("OPEN");
    }

    @Test
    void shouldRejectDigestMismatchWithoutPersistingManifest() {
        assertThatThrownBy(() -> registrationService.register(registrationCommand(
                "cccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccc"
        ))).isInstanceOf(ManifestRegistrationService.ManifestDigestMismatchException.class);

        assertThat(jdbcTemplate.queryForObject("""
                SELECT COUNT(*) FROM dataset_output_manifest WHERE write_intent_id = ?
                """, Integer.class, writeIntentId)).isZero();
        assertThat(jdbcTemplate.queryForObject("""
                SELECT status FROM dataset_write_intent WHERE write_intent_id = ?
                """, String.class, writeIntentId)).isEqualTo("OPEN");
    }

    @Test
    void shouldRejectDifferentManifestAfterFirstRegistration() {
        ManifestRegistrationService.RegisterManifestCommand firstCommand =
                registrationCommand(sha256(body));
        registrationService.register(firstCommand);

        String replacement = manifestBody("manifest-replacement-" + datasetId, "orders-v2");
        when(manifestResolver.resolve(manifestRef)).thenReturn(
                new ResolvedOutputManifest(replacement.getBytes(StandardCharsets.UTF_8), "generation-18")
        );

        assertThatThrownBy(() -> registrationService.register(
                registrationCommand(sha256(replacement))
        )).isInstanceOf(ManifestRegistrationService.ManifestImmutableConflictException.class);

        assertThat(jdbcTemplate.queryForObject("""
                SELECT manifest_id FROM dataset_output_manifest WHERE write_intent_id = ?
                """, String.class, writeIntentId)).isEqualTo("manifest-" + datasetId);
        assertThat(jdbcTemplate.queryForObject("""
                SELECT COUNT(*) FROM dataset_manifest_object
                WHERE manifest_id = ? AND physical_object_version = 'orders-v1'
                """, Integer.class, "manifest-" + datasetId)).isEqualTo(1);
    }

    /**
     * <pre>
     * 验证 HTTP 层拒绝用不同内容替换已登记 Manifest
     * 用途：确认 Controller 将不可变冲突映射为 HTTP 409 和 MANIFEST_IMMUTABLE_CONFLICT。
     * 1. 使用本用例新建的 Write Intent，不读取本地联调已经登记的数据。
     * 2. 首次 POST 登记 Manifest A；随后同一 manifestRef 的 Resolver 改为 Manifest B。
     * 3. Manifest B 使用不同 manifestId、不同成员版本，并提交 B 的正确 SHA-256。
     * 4. 冲突后主记录、成员、Intent 状态和登记迁移必须仍保持为 A。
     * </pre>
     */
    @Test
    void shouldReturnHttpConflictWhenDifferentManifestReplacesRegisteredContent() throws Exception {
        String manifestAId = "manifest-" + datasetId;
        // 当前测试环境没有独立 MockMvc Bean；直接复用 Spring Boot 4 集成测试的 WebApplicationContext。
        MockMvc mockMvc = MockMvcBuilders.webAppContextSetup(webApplicationContext).build();

        mockMvc.perform(post("/internal/write-intents/{writeIntentId}/manifest", writeIntentId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(registrationRequestJson(sha256(body))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.manifestId").value(manifestAId))
                .andExpect(jsonPath("$.status").value("OUTPUT_REGISTERED"));

        String manifestBId = "manifest-b-" + datasetId;
        String manifestB = manifestBody(manifestBId, "orders-v2");
        when(manifestResolver.resolve(manifestRef)).thenReturn(
                new ResolvedOutputManifest(manifestB.getBytes(StandardCharsets.UTF_8), "generation-18")
        );

        mockMvc.perform(post("/internal/write-intents/{writeIntentId}/manifest", writeIntentId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(registrationRequestJson(sha256(manifestB))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("MANIFEST_IMMUTABLE_CONFLICT"));

        // 不可变性：第二次请求不得替换已登记 Manifest，数据库仍只保留 A 的主记录和成员。
        assertThat(jdbcTemplate.queryForObject("""
                SELECT COUNT(*) FROM dataset_output_manifest WHERE write_intent_id = ?
                """, Integer.class, writeIntentId)).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject("""
                SELECT manifest_id FROM dataset_output_manifest WHERE write_intent_id = ?
                """, String.class, writeIntentId)).isEqualTo(manifestAId);
        assertThat(jdbcTemplate.queryForObject("""
                SELECT COUNT(*) FROM dataset_manifest_object
                WHERE manifest_id IN (
                    SELECT manifest_id FROM dataset_output_manifest WHERE write_intent_id = ?
                )
                """, Integer.class, writeIntentId)).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject("""
                SELECT physical_object_version FROM dataset_manifest_object WHERE manifest_id = ?
                """, String.class, manifestAId)).isEqualTo("orders-v1");
        assertThat(jdbcTemplate.queryForObject("""
                SELECT COUNT(*) FROM dataset_manifest_object WHERE manifest_id = ?
                """, Integer.class, manifestBId)).isZero();
        assertThat(jdbcTemplate.queryForObject("""
                SELECT status FROM dataset_write_intent WHERE write_intent_id = ?
                """, String.class, writeIntentId)).isEqualTo("OUTPUT_REGISTERED");
        assertThat(jdbcTemplate.queryForObject("""
                SELECT COUNT(*) FROM dataset_publication_state_transition
                WHERE aggregate_type = 'WRITE_INTENT' AND aggregate_id = ?
                  AND from_state = 'OPEN' AND to_state = 'OUTPUT_REGISTERED'
                  AND reason_code = 'OUTPUT_MANIFEST_REGISTERED'
                """, Integer.class, writeIntentId)).isEqualTo(1);
    }

    @Test
    void persists128CharacterTaskIdIntoRegistrationCorrelationId() {
        String longDatasetId = "m128-" + UUID.randomUUID().toString().replace("-", "");
        String taskId = "t".repeat(128);
        String attemptId = "attempt-t128";
        String longManifestRef = "manifest://worker/output/" + longDatasetId;
        WriteIntentService.CreateWriteIntentCommand longCommand = new WriteIntentService.CreateWriteIntentCommand(
                longDatasetId, taskId, attemptId, 1,
                "e-" + longDatasetId, "manifest-integration-test", "k-" + longDatasetId,
                "orders-pipeline", "pipeline-v1", "manifest://input/" + longDatasetId,
                "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb",
                "orders-contract", "contract-v1", "orders-schema-v1", "c".repeat(64),
                "manifest-integration-test"
        );
        when(taskControlClient.findAccepted(taskId, attemptId, 1L, longCommand.eventId()))
                .thenReturn(Optional.of(new AcceptedExecutionResult(
                        taskId, attemptId, 1L, longCommand.eventId(), "SUCCEEDED",
                        longManifestRef, WORKER_DIGEST, null, null,
                        LocalDateTime.of(2026, 12, 10, 10, 0))));
        String longIntentId = null;
        try {
            longIntentId = writeIntentService.create(longCommand).writeIntentId();
            String longBody = manifestBodyFor(longCommand, "manifest-t128", "orders-v1");
            when(physicalLocatorValidator.isAllowedForAttempt(
                    org.mockito.ArgumentMatchers.anyString(),
                    org.mockito.ArgumentMatchers.eq(taskId),
                    org.mockito.ArgumentMatchers.eq(attemptId),
                    org.mockito.ArgumentMatchers.eq(1L),
                    org.mockito.ArgumentMatchers.isNull()
            )).thenReturn(true);
            when(manifestResolver.resolve(longManifestRef)).thenReturn(
                    new ResolvedOutputManifest(longBody.getBytes(StandardCharsets.UTF_8), "generation-17")
            );

            ManifestRegistrationService.ManifestRegistrationResult registered = registrationService.register(
                    new ManifestRegistrationService.RegisterManifestCommand(
                            longIntentId, longManifestRef, sha256(longBody), "manifest-integration-test"
                    )
            );

            assertThat(registered.status()).isEqualTo("OUTPUT_REGISTERED");
            assertThat(registered.memberCount()).isEqualTo(1);
            assertThat(jdbcTemplate.queryForObject("""
                    SELECT task_id FROM dataset_write_intent WHERE write_intent_id = ? AND attempt_id = ?
                    """, String.class, longIntentId, attemptId)).isEqualTo(taskId);
            String correlationId = jdbcTemplate.queryForObject("""
                    SELECT correlation_id FROM dataset_publication_state_transition
                    WHERE aggregate_type = 'WRITE_INTENT' AND aggregate_id = ?
                      AND reason_code = 'OUTPUT_MANIFEST_REGISTERED'
                    """, String.class, longIntentId);
            assertThat(correlationId).isEqualTo(taskId).hasSize(128);
        } finally {
            if (longIntentId != null) {
                jdbcTemplate.update("""
                        DELETE FROM dataset_publication_state_transition
                        WHERE aggregate_type = 'WRITE_INTENT' AND aggregate_id = ?
                        """, longIntentId);
                jdbcTemplate.update("""
                        DELETE FROM dataset_manifest_object
                        WHERE manifest_id IN (
                            SELECT manifest_id FROM dataset_output_manifest WHERE write_intent_id = ?
                        )
                        """, longIntentId);
                jdbcTemplate.update("DELETE FROM dataset_output_manifest WHERE write_intent_id = ?", longIntentId);
                jdbcTemplate.update("DELETE FROM dataset_published_pointer WHERE dataset_id = ?", longDatasetId);
                jdbcTemplate.update("DELETE FROM dataset_write_intent WHERE write_intent_id = ?", longIntentId);
            }
        }
    }

    @Test
    void shouldRejectWorkerReferenceDifferentFromIntentSnapshotBeforeStorageRead() {
        assertThatThrownBy(() -> registrationService.register(
                new ManifestRegistrationService.RegisterManifestCommand(
                        writeIntentId, "manifest://worker/other", sha256(body), "manifest-integration-test"
                )
        )).isInstanceOf(ManifestRegistrationService.ManifestReferenceMismatchException.class);
    }

    private ManifestRegistrationService.RegisterManifestCommand registrationCommand(String digest) {
        return new ManifestRegistrationService.RegisterManifestCommand(
                writeIntentId, manifestRef, digest, "manifest-integration-test"
        );
    }

    private String registrationRequestJson(String digest) {
        return """
                {"manifestRef":"%s","manifestDigest":"%s","actorId":"manifest-integration-test"}
                """.formatted(manifestRef, digest).trim();
    }

    private AcceptedExecutionResult acceptedResult(String outcome) {
        return new AcceptedExecutionResult(
                intentCommand.taskId(),
                intentCommand.attemptId(),
                intentCommand.fencingToken(),
                intentCommand.eventId(),
                outcome,
                manifestRef,
                WORKER_DIGEST,
                null,
                null,
                LocalDateTime.of(2026, 12, 10, 10, 0)
        );
    }

    private String manifestBodyFor(
            WriteIntentService.CreateWriteIntentCommand command,
            String manifestId,
            String physicalObjectVersion
    ) {
        WriteIntentService.CreateWriteIntentCommand original = intentCommand;
        intentCommand = command;
        try {
            return manifestBody(manifestId, physicalObjectVersion);
        } finally {
            intentCommand = original;
        }
    }

    private String manifestBody(String manifestId, String physicalObjectVersion) {
        return """
                {
                  "manifestId": "%s",
                  "manifestVersion": "2",
                  "taskId": "%s",
                  "attemptId": "%s",
                  "fencingToken": 1,
                  "members": [
                    {
                      "objectKey": "orders",
                      "logicalObjectId": "orders-table",
                      "objectKind": "TABLE",
                      "physicalLocator": "teststore://%s/%s/1/orders",
                      "storageEngine": "DORIS",
                      "storageProfileId": "doris-poc",
                      "physicalObjectVersion": "%s",
                      "schemaDigest": "dddddddddddddddddddddddddddddddddddddddddddddddddddddddddddddddd",
                      "contentDigest": "eeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeee",
                      "rowCount": 12,
                      "byteSize": 4096
                    }
                  ]
                }
                """.formatted(
                manifestId, intentCommand.taskId(), intentCommand.attemptId(),
                intentCommand.taskId(), intentCommand.attemptId(), physicalObjectVersion
        );
    }

    private String sha256(String value) {
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8))
            );
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException(exception);
        }
    }
}
