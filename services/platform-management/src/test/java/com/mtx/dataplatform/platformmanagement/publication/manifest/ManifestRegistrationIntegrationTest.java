package com.mtx.dataplatform.platformmanagement.publication.manifest;

import com.mtx.dataplatform.contracts.AcceptedExecutionResult;
import com.mtx.dataplatform.platformmanagement.publication.WriteIntentService;
import com.mtx.dataplatform.platformmanagement.publication.manifest.OutputManifestResolver.ResolvedOutputManifest;
import com.mtx.dataplatform.platformmanagement.taskcontrol.TaskControlAcceptedExecutionResultClient;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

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

/**
 * <pre>
 * Output Manifest 登记集成测试
 * 用途：验证 Accepted Result 预检、原始正文摘要、Manifest/成员持久化、状态审计和不可变幂等语义。
 * 1. 使用真实 MySQL/Flyway 表结构，Task Control、Resolver 和物理定位策略通过测试替身隔离。
 * 2. 验证远程预检失败或摘要错误时不留下部分登记。
 * 3. 验证同一正文重试幂等，不同正文不能覆盖已登记 Manifest。
 * </pre>
 */
@ActiveProfiles("test")
@SpringBootTest(properties = {
        "spring.cloud.nacos.discovery.enabled=false",
        "platform.publication.manifest-registration.enabled=true"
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

    @MockitoBean
    private TaskControlAcceptedExecutionResultClient taskControlClient;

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
                org.mockito.ArgumentMatchers.eq(intentCommand.fencingToken())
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
                SELECT status FROM dataset_write_intent WHERE write_intent_id = ?
                """, String.class, writeIntentId)).isEqualTo("OUTPUT_REGISTERED");
        assertThat(jdbcTemplate.queryForObject("""
                SELECT COUNT(*) FROM dataset_publication_state_transition
                WHERE aggregate_type = 'WRITE_INTENT' AND aggregate_id = ?
                  AND from_state = 'READY_TO_PUBLISH' AND to_state = 'OUTPUT_REGISTERED'
                  AND reason_code = 'OUTPUT_MANIFEST_REGISTERED'
                """, Integer.class, writeIntentId)).isEqualTo(1);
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
                """, String.class, writeIntentId)).isEqualTo("READY_TO_PUBLISH");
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

    private String manifestBody(String manifestId, String physicalObjectVersion) {
        return """
                {
                  "manifestId": "%s",
                  "manifestVersion": "1",
                  "taskId": "%s",
                  "attemptId": "%s",
                  "fencingToken": 1,
                  "members": [
                    {
                      "objectKey": "orders",
                      "logicalObjectId": "orders-table",
                      "objectKind": "TABLE",
                      "physicalLocator": "teststore://%s/%s/1/orders",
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
