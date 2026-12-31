package com.mtx.dataplatform.platformmanagement.publication;

import com.mtx.dataplatform.contracts.AcceptedExecutionResult;
import com.mtx.dataplatform.contracts.example.AdsMeituanOrderDailyMetricReadModel;
import com.mtx.dataplatform.contracts.example.DwsMeituanOrderStatusDailyReadModel;
import com.mtx.dataplatform.platformmanagement.metadata.DatasetReadContractRegistryService;
import com.mtx.dataplatform.platformmanagement.taskcontrol.TaskControlAcceptedExecutionResultClient;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.util.HexFormat;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;

/**
 * ADS 自动发布的真实 MySQL + 真实文件集成测试。
 *
 * <p>只替换 Task Control 客户端（跨服务 HTTP），其余全部为真实实现：WriteIntent、Manifest 登记、
 * Validation 规则集、Preparation、Publication 事务与 Pointer CAS。
 * 因此本测试证明的是「ADS Task 成功 → 一条 COMMITTED Publication → Pointer 前进一次」这一完整发布语义，
 * 而不是编排层的空壳调用。</p>
 *
 * <p>四个必须证明的边界：Validation 未通过时 Pointer 不前进；
 * 重复调用与并发调用不产生第二条 Publication；ADS 的 Intent 身份与 ODS/DWD/DIM/DWS 完全隔离；
 * ADS 发布不影响 DWS 已发布 Pointer（ADS 只是 DWS 的下游消费者，不回写上游）。</p>
 *
 * <p><b>本测试的 Manifest 成员是 LOCAL_FILE</b>：ADS 的真实成员是 Doris 物理行，
 * 但「发布编排」本身与存储引擎无关 —— 编排只关心 Manifest 字节、摘要与 Validation 裁决。
 * Doris 侧的证据（按表核验插件、content digest）由
 * {@code DorisPhysicalOutputVerifierAdsMeituanOrderDailyMetricTest} 与 Dev E2E 覆盖。</p>
 */
@ActiveProfiles("test")
@SpringBootTest(properties = {
        "spring.cloud.nacos.discovery.enabled=false",
        "platform.publication.manifest-registration.enabled=true",
        // 本测试只用一个事务化用例序列，2 条连接足够；共享 dev MySQL 的 max_connections 有限，
        // 默认 10 条连接会让整仓测试套件在多个缓存 Spring 上下文叠加时触发 "Too many connections"。
        "spring.datasource.hikari.maximum-pool-size=2",
        "spring.datasource.hikari.minimum-idle=0"
})
class MeituanAdsPublicationServiceIntegrationTest {

    private static final Path OUTPUT_ROOT = Path.of(
            System.getProperty("java.io.tmpdir"),
            "meituan-ads-publication-" + UUID.randomUUID()
    );
    private static final String SCHEMA_DIGEST = sha256Hex(
            "worker-runtime-simulation-output/v1".getBytes(StandardCharsets.UTF_8));
    private static final String DATASET_ID = AdsMeituanOrderDailyMetricReadModel.DATASET_ID;
    private static final String UPSTREAM_DWS_DATASET_ID = DwsMeituanOrderStatusDailyReadModel.DATASET_ID;

    @DynamicPropertySource
    static void outputRoot(DynamicPropertyRegistry registry) {
        registry.add("platform.publication.manifest-registration.local.root", OUTPUT_ROOT::toString);
    }

    @Autowired private MeituanAdsPublicationService service;
    @Autowired private DatasetReadContractRegistryService contractRegistry;
    @Autowired private JdbcTemplate jdbc;

    @MockitoBean private TaskControlAcceptedExecutionResultClient taskControlClient;

    private String taskId;
    private String attemptId;
    private String eventId;
    private String manifestRef;
    private String writeIntentId;
    private String publicationId;

    @BeforeEach
    void prepareDeclaredContractAndWorkerOutput() throws Exception {
        String suffix = UUID.randomUUID().toString().replace("-", "");
        taskId = "ads-task-" + suffix;
        attemptId = "ads-attempt-" + suffix;
        eventId = "ads-event-" + suffix;
        manifestRef = "localmanifest://" + taskId + "/" + attemptId + "/1/1/manifest.json";

        // 测试库可能残留上一次中断运行的 Pointer 行；先清空以断言「从 0 前进到 1」。
        jdbc.update("DELETE FROM dataset_published_pointer WHERE dataset_id = ?", DATASET_ID);

        // 声明式契约：与生产 bootstrap 使用同一份声明，重复登记幂等。
        var declared = AdsMeituanOrderDailyMetricReadModel.datasetReadContract();
        contractRegistry.registerDraft(declared);
        contractRegistry.publish(declared.identity());

        byte[] content = ("{\"stat_date\":\"2026-12-23\",\"synthetic\":\"" + suffix + "\"}\n")
                .getBytes(StandardCharsets.UTF_8);
        String contentDigest = sha256Hex(content);
        Path attemptDirectory = OUTPUT_ROOT.resolve(taskId).resolve(attemptId).resolve("1").resolve("1");
        Files.createDirectories(attemptDirectory.resolve("objects"));
        Files.write(attemptDirectory.resolve("objects/output.json"), content);
        Files.writeString(attemptDirectory.resolve("manifest.json"), manifest(
                taskId, attemptId, contentDigest, content.length));

        when(taskControlClient.findAccepted(taskId, attemptId, 1L, eventId))
                .thenReturn(Optional.of(new AcceptedExecutionResult(
                        taskId, attemptId, 1L, eventId, "SUCCEEDED", manifestRef,
                        sha256Hex("worker-result".getBytes(StandardCharsets.UTF_8)),
                        null, null, LocalDateTime.now())));
    }

    @AfterEach
    void cleanFixtures() throws Exception {
        if (writeIntentId != null) {
            jdbc.update("UPDATE dataset_write_intent SET selected_validation_run_id = NULL WHERE write_intent_id = ?",
                    writeIntentId);
            jdbc.update("""
                    DELETE FROM dataset_validation_rule_result
                    WHERE validation_run_id IN (
                        SELECT validation_run_id FROM dataset_validation_run WHERE write_intent_id = ?
                    )
                    """, writeIntentId);
            jdbc.update("DELETE FROM dataset_validation_run WHERE write_intent_id = ?", writeIntentId);
            jdbc.update("""
                    DELETE FROM dataset_publication_state_transition
                    WHERE (aggregate_type = 'POINTER' AND aggregate_id = ?)
                       OR (aggregate_type = 'PUBLICATION' AND aggregate_id = ?)
                       OR (aggregate_type = 'WRITE_INTENT' AND aggregate_id = ?)
                    """, DATASET_ID, publicationId, writeIntentId);
            jdbc.update("DELETE FROM dataset_publication_event_outbox WHERE publication_id = ?", publicationId);
            jdbc.update("DELETE FROM dataset_published_pointer WHERE dataset_id = ?", DATASET_ID);
            jdbc.update("DELETE FROM dataset_publication WHERE write_intent_id = ?", writeIntentId);
            jdbc.update("DELETE FROM dataset_version WHERE write_intent_id = ?", writeIntentId);
            jdbc.update("""
                    DELETE FROM dataset_manifest_object
                    WHERE manifest_id IN (
                        SELECT manifest_id FROM dataset_output_manifest WHERE write_intent_id = ?
                    )
                    """, writeIntentId);
            jdbc.update("DELETE FROM dataset_output_manifest WHERE write_intent_id = ?", writeIntentId);
            jdbc.update("DELETE FROM dataset_write_intent WHERE write_intent_id = ?", writeIntentId);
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
    void succeededAdsTaskIsPublishedAndPointerAdvancesOnce() {
        MeituanAdsPublicationService.Result result = service.publishSucceededTransform(command());
        writeIntentId = result.writeIntentId();
        publicationId = result.publicationId();

        assertThat(result.intentStatus()).isEqualTo("PUBLISHED");
        assertThat(result.publicationStatus()).isEqualTo("COMMITTED");

        assertThat(jdbc.queryForObject("""
                SELECT status = 'PUBLISHED' AND caller_scope = 'meituan-ads-auto'
                FROM dataset_write_intent WHERE write_intent_id = ?
                """, Boolean.class, writeIntentId)).isTrue();
        assertThat(jdbc.queryForObject("""
                SELECT content_state = 'AVAILABLE' FROM dataset_version WHERE write_intent_id = ?
                """, Boolean.class, writeIntentId)).isTrue();
        assertThat(jdbc.queryForObject("""
                SELECT current_dataset_version_id IS NOT NULL AND current_publication_id = ?
                FROM dataset_published_pointer WHERE dataset_id = ?
                """, Boolean.class, publicationId, DATASET_ID)).isTrue();
        // ADS 是链路末端：不得写入 publication committed Outbox（那是 ODS → DWD 的触发通道）。
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM dataset_publication_event_outbox WHERE publication_id = ?
                """, Integer.class, publicationId)).isZero();
        // Intent 绑定的是 ADS 契约身份，而不是上游 DWS 契约。
        assertThat(jdbc.queryForObject("""
                SELECT contract_id FROM dataset_write_intent WHERE write_intent_id = ?
                """, String.class, writeIntentId))
                .isEqualTo(AdsMeituanOrderDailyMetricReadModel.CONTRACT_ID);
    }

    @Test
    void retryAfterCommitDoesNotCreateSecondIntentOrPublication() {
        MeituanAdsPublicationService.Result first = service.publishSucceededTransform(command());
        writeIntentId = first.writeIntentId();
        publicationId = first.publicationId();

        MeituanAdsPublicationService.Result second = service.publishSucceededTransform(command());

        assertThat(second.writeIntentId()).isEqualTo(first.writeIntentId());
        assertThat(second.publicationId()).isEqualTo(first.publicationId());
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM dataset_write_intent
                WHERE dataset_id = ? AND task_id = ? AND attempt_id = ?
                """, Integer.class, DATASET_ID, taskId, attemptId)).isEqualTo(1);
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM dataset_publication WHERE write_intent_id = ?
                """, Integer.class, first.writeIntentId())).isEqualTo(1);
        // Pointer 只前进一次。
        assertThat(jdbc.queryForObject("""
                SELECT pointer_revision FROM dataset_published_pointer WHERE dataset_id = ?
                """, Long.class, DATASET_ID)).isEqualTo(1L);
    }

    @Test
    void concurrentDuplicateRequestsConvergeToOneIntentAndPublication() throws Exception {
        int callers = 3;
        var executor = java.util.concurrent.Executors.newFixedThreadPool(callers);
        var start = new java.util.concurrent.CountDownLatch(1);
        java.util.List<java.util.concurrent.Future<MeituanAdsPublicationService.Result>> futures =
                new java.util.ArrayList<>();
        try {
            for (int i = 0; i < callers; i++) {
                futures.add(executor.submit(() -> {
                    start.await(5, java.util.concurrent.TimeUnit.SECONDS);
                    return service.publishSucceededTransform(command());
                }));
            }
            start.countDown();
            java.util.List<MeituanAdsPublicationService.Result> results = new java.util.ArrayList<>();
            for (var future : futures) {
                // 并发重复请求允许个别调用失败（唯一键冲突路径），成功的那次必须收敛到同一身份。
                try {
                    results.add(future.get(30, java.util.concurrent.TimeUnit.SECONDS));
                } catch (java.util.concurrent.ExecutionException ignored) {
                    // 冲突请求不影响最终事实；下方直接核对数据库。
                }
            }
            assertThat(results).isNotEmpty();
            writeIntentId = results.getFirst().writeIntentId();
            publicationId = results.getFirst().publicationId();
            assertThat(results).allSatisfy(result ->
                    assertThat(result.writeIntentId()).isEqualTo(results.getFirst().writeIntentId()));
        } finally {
            executor.shutdownNow();
        }

        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM dataset_write_intent
                WHERE dataset_id = ? AND task_id = ? AND attempt_id = ?
                """, Integer.class, DATASET_ID, taskId, attemptId)).isEqualTo(1);
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM dataset_publication WHERE write_intent_id = ?
                """, Integer.class, writeIntentId)).isEqualTo(1);
        assertThat(jdbc.queryForObject("""
                SELECT pointer_revision FROM dataset_published_pointer WHERE dataset_id = ?
                """, Long.class, DATASET_ID)).isEqualTo(1L);
    }

    @Test
    void validationFailureDoesNotAdvancePointer() {
        // 物理对象内容与 Manifest 声明的 contentDigest 不一致：Validation 必须判 FAILED。
        writeManifest(manifest(taskId, attemptId, "f".repeat(64), 3));

        assertThatThrownBy(() -> service.publishSucceededTransform(command()))
                .isInstanceOf(RuntimeException.class)
                .hasMessageContaining("MEITUAN_ADS_VALIDATION_NOT_PASSED");

        String intentId = jdbc.queryForObject("""
                SELECT write_intent_id FROM dataset_write_intent
                WHERE dataset_id = ? AND task_id = ? AND attempt_id = ?
                """, String.class, DATASET_ID, taskId, attemptId);
        writeIntentId = intentId;

        // Intent 被既有 Validation 完成语义终结为 REJECTED，未进入准备与发布。
        assertThat(jdbc.queryForObject("""
                SELECT status FROM dataset_write_intent WHERE write_intent_id = ?
                """, String.class, intentId)).isEqualTo("REJECTED");
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM dataset_publication WHERE write_intent_id = ?
                """, Integer.class, intentId)).isZero();
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM dataset_version WHERE write_intent_id = ?
                """, Integer.class, intentId)).isZero();
        // Pointer 不得前进：Revision 仍为初始化值 0，且没有当前版本。
        assertThat(jdbc.queryForObject("""
                SELECT pointer_revision FROM dataset_published_pointer WHERE dataset_id = ?
                """, Long.class, DATASET_ID)).isZero();
        assertThat(jdbc.queryForObject("""
                SELECT current_dataset_version_id FROM dataset_published_pointer WHERE dataset_id = ?
                """, String.class, DATASET_ID)).isNull();
    }

    @Test
    void manifestOutsideAttemptDirectoryIsNotPublished() {
        // 物理定位符指向另一个 Attempt：Manifest 解析必须拒绝，Publication 不得产生。
        writeManifest(manifest(taskId, "other-attempt", sha256Hex("x".getBytes()), 3));

        assertThatThrownBy(() -> service.publishSucceededTransform(command()))
                .isInstanceOf(RuntimeException.class);

        String intentId = jdbc.queryForObject("""
                SELECT write_intent_id FROM dataset_write_intent
                WHERE dataset_id = ? AND task_id = ? AND attempt_id = ?
                """, String.class, DATASET_ID, taskId, attemptId);
        writeIntentId = intentId;

        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM dataset_publication p
                JOIN dataset_write_intent i ON i.write_intent_id = p.write_intent_id
                WHERE i.task_id = ?
                """, Integer.class, taskId)).isZero();
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM dataset_published_pointer WHERE dataset_id = ? AND pointer_revision > 0
                """, Integer.class, DATASET_ID)).isZero();
    }

    @Test
    void failedAcceptedResultIsNotPublished() {
        when(taskControlClient.findAccepted(taskId, attemptId, 1L, eventId))
                .thenReturn(Optional.of(new AcceptedExecutionResult(
                        taskId, attemptId, 1L, eventId, "FAILED", null,
                        null, "TRANSFORM_VALIDATION", "MEITUAN_ADS_NO_PUBLISHED_DWS_INPUT",
                        LocalDateTime.now())));

        assertThatThrownBy(() -> service.publishSucceededTransform(command()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("MEITUAN_ADS_ACCEPTED_RESULT_NOT_SUCCEEDED");

        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM dataset_write_intent
                WHERE dataset_id = ? AND task_id = ? AND attempt_id = ?
                """, Integer.class, DATASET_ID, taskId, attemptId)).isZero();
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM dataset_published_pointer WHERE dataset_id = ? AND pointer_revision > 0
                """, Integer.class, DATASET_ID)).isZero();
    }

    /**
     * ADS 发布不得触碰上游 DWS 的已发布 Pointer。
     *
     * <p>ADS 只消费已发布 DWS 数据（由 Worker 侧 {@code AdsPublishedDwsOrderDailySource} 保证），
     * 发布动作本身只推进 ADS 自己的 Pointer；任何回写上游的行为都会破坏 DWS 已验收的发布边界。</p>
     */
    @Test
    void adsPublicationDoesNotTouchUpstreamDwsPointer() {
        Long dwsRevisionBefore = jdbc.query("""
                SELECT pointer_revision FROM dataset_published_pointer WHERE dataset_id = ?
                """, rs -> rs.next() ? rs.getLong(1) : null, UPSTREAM_DWS_DATASET_ID);

        MeituanAdsPublicationService.Result result = service.publishSucceededTransform(command());
        writeIntentId = result.writeIntentId();
        publicationId = result.publicationId();

        Long dwsRevisionAfter = jdbc.query("""
                SELECT pointer_revision FROM dataset_published_pointer WHERE dataset_id = ?
                """, rs -> rs.next() ? rs.getLong(1) : null, UPSTREAM_DWS_DATASET_ID);

        assertThat(dwsRevisionAfter).isEqualTo(dwsRevisionBefore);
        // ADS 自己的 Intent / Publication 没有写入任何 DWS 身份。
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM dataset_write_intent
                WHERE write_intent_id = ? AND dataset_id = ?
                """, Integer.class, writeIntentId, UPSTREAM_DWS_DATASET_ID)).isZero();
    }

    @Test
    void adsIdempotencyKeyIsIsolatedFromOtherLayers() {
        assertThat(MeituanAdsPublicationService.idempotencyKey("t1", "a1"))
                .isEqualTo("meituan-ads-publication-t1-a1")
                .isNotEqualTo("meituan-ods-publication-t1-a1")
                .isNotEqualTo("meituan-dwd-publication-t1-a1")
                .isNotEqualTo("meituan-dim-publication-t1-a1")
                .isNotEqualTo("meituan-dws-publication-t1-a1");
    }

    private void writeManifest(String manifestJson) {
        Path attemptDirectory = OUTPUT_ROOT.resolve(taskId).resolve(attemptId).resolve("1").resolve("1");
        try {
            Files.createDirectories(attemptDirectory);
            Files.writeString(attemptDirectory.resolve("manifest.json"), manifestJson);
        } catch (java.io.IOException exception) {
            throw new IllegalStateException(exception);
        }
    }

    private static String manifest(String task, String attempt, String contentDigest, int byteSize) {
        return """
                {
                  "manifestId": "%s",
                  "manifestVersion": "2",
                  "taskId": "%s",
                  "attemptId": "%s",
                  "fencingToken": 1,
                  "claimGeneration": 1,
                  "members": [{
                    "objectKey": "output.json",
                    "logicalObjectId": "worker-output",
                    "objectKind": "OBJECT",
                    "storageEngine": "LOCAL_FILE",
                    "storageProfileId": "local-worker-output-v1",
                    "physicalLocator": "localobject://%s/%s/1/1/objects/output.json",
                    "physicalObjectVersion": "sha256:%s",
                    "schemaDigest": "%s",
                    "contentDigest": "%s",
                    "byteSize": %d
                  }]
                }
                """.formatted(task.substring(0, 32), task, attempt, task, attempt,
                contentDigest, SCHEMA_DIGEST, contentDigest, byteSize);
    }

    private MeituanAdsPublicationService.Command command() {
        return new MeituanAdsPublicationService.Command(
                taskId, attemptId, 1L, eventId,
                "203cdb3f-0a84-430a-9973-c227736524e2", "v1",
                "dws-window://2026-12-23", "c".repeat(64));
    }

    private static String sha256Hex(byte[] content) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
        } catch (java.security.NoSuchAlgorithmException exception) {
            throw new IllegalStateException(exception);
        }
    }
}
