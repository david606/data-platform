package com.mtx.dataplatform.platformmanagement.publication;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.example.DwsMeituanOrderStatusDailyReadModel;
import com.mtx.dataplatform.contracts.window.DwsWindowReference;
import com.mtx.dataplatform.platformmanagement.JacksonObjectMapperTestConfiguration;
import com.mtx.dataplatform.platformmanagement.publication.pointer.PointerInitializationResult;
import com.mtx.dataplatform.platformmanagement.publication.pointer.PublishedPointerRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * DWS Publication COMMITTED 必须在<b>同一事务</b>写入 ADS 触发 Outbox。
 *
 * <p>本测试使用真实 MySQL 与真实 {@link DatasetPublicationService} 事务，只准备前置控制面事实
 * （Intent / Manifest / Validation / Version / PREPARED Publication），因此证明的是：
 * 发布提交与事件生成不可分割 —— 输入事实不完整时 Publication 保持 PREPARED 且零 Outbox 行；
 * 成功提交时恰好一行，且重复 publish 不会追加第二行。</p>
 */
@ActiveProfiles("test")
@Import(JacksonObjectMapperTestConfiguration.class)
@SpringBootTest(properties = {
        "spring.cloud.nacos.discovery.enabled=false",
        "spring.datasource.hikari.maximum-pool-size=2",
        "spring.datasource.hikari.minimum-idle=0"
})
class MeituanDwsAdsTriggerPublicationIntegrationTest {

    private static final byte[] HASH = new byte[32];
    private static final String DATASET_ID = DwsMeituanOrderStatusDailyReadModel.DATASET_ID;

    @Autowired private DatasetPublicationService publicationService;
    @Autowired private PublishedPointerRepository pointerRepository;
    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private ObjectMapper objectMapper;

    private String intentId;
    private String manifestId;
    private String validationRunId;
    private String versionId;
    private String publicationId;
    private String statDate;

    @BeforeEach
    void createPreparedDwsPublication() {
        String suffix = UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        // 固定统计日：摘要不匹配用例需要一个确定不同于 ref 的日期，随机日期会让该用例偶发失效。
        statDate = "2026-12-31";
        intentId = "dws-ads-intent-" + suffix;
        manifestId = "dws-ads-manifest-" + suffix;
        validationRunId = "dws-ads-validation-" + suffix;
        versionId = "dws-ads-version-" + suffix;
        publicationId = "dws-ads-publication-" + suffix;

        jdbcTemplate.update("DELETE FROM dataset_publication_event_outbox WHERE publication_id LIKE 'dws-ads-publication-%'");
        jdbcTemplate.update("DELETE FROM dataset_published_pointer WHERE dataset_id = ?", DATASET_ID);
        jdbcTemplate.update("DELETE FROM dataset_publication WHERE dataset_id = ?", DATASET_ID);
        jdbcTemplate.update("DELETE FROM dataset_version WHERE dataset_id = ?", DATASET_ID);

        PointerInitializationResult pointer = pointerRepository.initialize(DATASET_ID);
        assertThat(pointer.pointer().pointerRevision()).isZero();

        // 关键前置：Intent 的 input_manifest_ref/digest 就是 DWS 发布时登记的输入事实，
        // 下游 ADS 任务必须原样继承这一对值。
        jdbcTemplate.update("""
                INSERT INTO dataset_write_intent (
                    write_intent_id, dataset_id, task_id, attempt_id, fencing_token,
                    caller_scope, idempotency_key, request_hash,
                    pipeline_id, pipeline_version, input_manifest_ref, input_manifest_digest,
                    contract_id, contract_version, output_schema_version, contract_digest,
                    expected_pointer_revision, expected_dataset_version_id,
                    selected_validation_run_id, status, state_revision, created_at, updated_at
                ) VALUES (
                    ?, ?, ?, ?, 1,
                    'meituan-dws-ads-trigger-test', ?, ?,
                    'pipeline', 'v1', ?, ?,
                    'contract', 'v1', 'schema-v1', ?,
                    0, NULL, NULL, 'PUBLISHING', 4, UTC_TIMESTAMP(6), UTC_TIMESTAMP(6)
                )
                """, intentId, DATASET_ID, "dws-task-" + suffix, "dws-attempt-" + suffix,
                intentId, HASH,
                DwsWindowReference.format(statDate), digestBytes(statDate), HASH);

        jdbcTemplate.update("""
                INSERT INTO dataset_output_manifest (
                    manifest_id, write_intent_id, manifest_ref, manifest_digest,
                    manifest_schema_version, claim_generation, member_count, registered_at
                ) VALUES (?, ?, 'manifest-ref', ?, 'manifest-v1', 1, 1, UTC_TIMESTAMP(6))
                """, manifestId, intentId, HASH);

        jdbcTemplate.update("""
                INSERT INTO dataset_manifest_object (
                    manifest_object_id, manifest_id, object_key, logical_object_id,
                    object_kind, physical_locator, physical_object_version, schema_digest,
                    content_digest, row_count, byte_size, registered_at
                ) VALUES (
                    ?, ?, 'object-1', 'dws-meituan-order-status-daily', 'TABLE',
                    'doris://data_platform_poc/dws_meituan_order_status_daily/t/a/1/1', 'object-version-1', ?,
                    ?, 1, 128, UTC_TIMESTAMP(6)
                )
                """, "dws-ads-object-" + suffix, manifestId, HASH, HASH);

        jdbcTemplate.update("""
                INSERT INTO dataset_validation_run (
                    validation_run_id, write_intent_id, manifest_id, manifest_digest,
                    contract_version, rule_set_id, rule_set_version, result,
                    required_rule_count, passed_rule_count, failed_rule_count,
                    indeterminate_rule_count, started_at, completed_at, created_at
                ) VALUES (
                    ?, ?, ?, ?, 'v1', 'default', 'v1', 'PASSED',
                    1, 1, 0, 0, UTC_TIMESTAMP(6), UTC_TIMESTAMP(6), UTC_TIMESTAMP(6)
                )
                """, validationRunId, intentId, manifestId, HASH);

        jdbcTemplate.update("""
                UPDATE dataset_write_intent SET selected_validation_run_id = ? WHERE write_intent_id = ?
                """, validationRunId, intentId);

        jdbcTemplate.update("""
                INSERT INTO dataset_version (
                    dataset_version_id, dataset_id, dataset_version, write_intent_id,
                    manifest_id, manifest_digest, schema_version, contract_id, contract_version,
                    contract_digest, created_at, content_state
                ) VALUES (?, ?, ?, ?, ?, ?, 'schema-v1', 'contract', 'v1', ?, UTC_TIMESTAMP(6), 'PREPARED')
                """, versionId, DATASET_ID, "v-" + suffix, intentId, manifestId, HASH, HASH);

        jdbcTemplate.update("""
                INSERT INTO dataset_publication (
                    publication_id, dataset_id, publication_type, write_intent_id,
                    target_dataset_version_id, previous_dataset_version_id,
                    expected_pointer_revision, request_hash, status, state_revision,
                    actor_id, created_at, updated_at
                ) VALUES (
                    ?, ?, 'PUBLISH', ?, ?, NULL,
                    0, ?, 'PREPARED', 0,
                    'meituan-dws-ads-trigger-test', UTC_TIMESTAMP(6), UTC_TIMESTAMP(6)
                )
                """, publicationId, DATASET_ID, intentId, versionId, HASH);

        String[][] intentTransitions = {
                {null, "OPEN", "WRITE_INTENT_CREATED"},
                {"OPEN", "OUTPUT_REGISTERED", "OUTPUT_MANIFEST_REGISTERED"},
                {"OUTPUT_REGISTERED", "VALIDATING", "VALIDATION_STARTED"},
                {"VALIDATING", "READY_TO_PUBLISH", "REQUIRED_VALIDATION_PASSED"},
                {"READY_TO_PUBLISH", "PUBLISHING", "PUBLISH_PREPARED"}
        };
        for (int i = 0; i < intentTransitions.length; i++) {
            jdbcTemplate.update("""
                    INSERT INTO dataset_publication_state_transition (
                        transition_id, aggregate_type, aggregate_id, transition_no,
                        from_state, to_state, reason_code, actor_id, occurred_at
                    ) VALUES (?, 'WRITE_INTENT', ?, ?, ?, ?, ?,
                              'meituan-dws-ads-trigger-test', UTC_TIMESTAMP(6))
                    """,
                    "dws-ads-intent-audit-" + suffix + "-" + i,
                    intentId, i,
                    intentTransitions[i][0],
                    intentTransitions[i][1],
                    intentTransitions[i][2]);
        }
    }

    @AfterEach
    void deleteFixtures() {
        if (publicationId == null) {
            return;
        }
        jdbcTemplate.update("""
                DELETE FROM dataset_publication_state_transition
                WHERE (aggregate_type = 'POINTER' AND aggregate_id = ?)
                   OR (aggregate_type = 'PUBLICATION' AND aggregate_id = ?)
                   OR (aggregate_type = 'WRITE_INTENT' AND aggregate_id = ?)
                """, DATASET_ID, publicationId, intentId);
        jdbcTemplate.update("DELETE FROM dataset_publication_event_outbox WHERE publication_id = ?", publicationId);
        jdbcTemplate.update("DELETE FROM dataset_published_pointer WHERE dataset_id = ?", DATASET_ID);
        jdbcTemplate.update("DELETE FROM dataset_publication WHERE publication_id = ?", publicationId);
        jdbcTemplate.update("DELETE FROM dataset_version WHERE dataset_version_id = ?", versionId);
        jdbcTemplate.update("UPDATE dataset_write_intent SET selected_validation_run_id = NULL WHERE write_intent_id = ?",
                intentId);
        jdbcTemplate.update("DELETE FROM dataset_validation_run WHERE validation_run_id = ?", validationRunId);
        jdbcTemplate.update("DELETE FROM dataset_manifest_object WHERE manifest_id = ?", manifestId);
        jdbcTemplate.update("DELETE FROM dataset_output_manifest WHERE manifest_id = ?", manifestId);
        jdbcTemplate.update("DELETE FROM dataset_write_intent WHERE write_intent_id = ?", intentId);
    }

    @Test
    void committedDwsPublicationWritesExactlyOneAdsTriggerOutboxRow() throws Exception {
        publicationService.publish(publicationId);
        // 重复提交必须命中既有 COMMITTED 分支，不追加第二行 Outbox。
        publicationService.publish(publicationId);

        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM dataset_publication_event_outbox WHERE publication_id = ?",
                Integer.class, publicationId)).isEqualTo(1);

        String payload = jdbcTemplate.queryForObject(
                "SELECT event_payload FROM dataset_publication_event_outbox WHERE publication_id = ?",
                String.class, publicationId);
        JsonNode envelope = objectMapper.readTree(payload);
        assertThat(envelope.path("eventType").asText()).isEqualTo("dataset.publication.committed");
        assertThat(envelope.path("schemaVersion").asInt()).isEqualTo(2);
        assertThat(envelope.path("correlationId").asText()).isEqualTo(publicationId);
        assertThat(envelope.path("payload").path("publicationId").asText()).isEqualTo(publicationId);
        assertThat(envelope.path("payload").path("datasetId").asText()).isEqualTo(DATASET_ID);
        assertThat(envelope.path("payload").path("datasetVersionId").asText()).isEqualTo(versionId);
        // 输入事实与 Intent 登记值逐字一致：不得重新推导。
        assertThat(envelope.path("payload").path("inputManifestRef").asText())
                .isEqualTo(DwsWindowReference.format(statDate));
        assertThat(envelope.path("payload").path("inputManifestDigest").asText())
                .isEqualTo(DwsWindowReference.version(statDate));
        // correlation_id 必须等于上游 publicationId。
        assertThat(envelope.path("correlationId").asText())
                .isEqualTo(envelope.path("payload").path("publicationId").asText());
    }

    @Test
    void invalidWindowDigestRollsBackPublicationAndWritesNoOutbox() {
        // 把 Intent 的摘要改成另一个日期：发布必须整体回滚，Publication 保持 PREPARED。
        jdbcTemplate.update("""
                UPDATE dataset_write_intent SET input_manifest_digest = ? WHERE write_intent_id = ?
                """, digestBytes("2026-12-26"), intentId);
        assertThatThrownBy(() -> publicationService.publish(publicationId))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining(MeituanDwsAdsTriggerOutboxWriter.DWS_WINDOW_DIGEST_MISMATCH);

        assertThat(jdbcTemplate.queryForObject(
                "SELECT status FROM dataset_publication WHERE publication_id = ?",
                String.class, publicationId)).isEqualTo("PREPARED");
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM dataset_publication_event_outbox WHERE publication_id = ?",
                Integer.class, publicationId)).isZero();
        // Pointer 未前进，Intent 仍停在 PUBLISHING，证明整个事务原子回滚。
        assertThat(jdbcTemplate.queryForObject(
                "SELECT status FROM dataset_write_intent WHERE write_intent_id = ?",
                String.class, intentId)).isEqualTo("PUBLISHING");
        assertThat(jdbcTemplate.queryForObject(
                "SELECT pointer_revision FROM dataset_published_pointer WHERE dataset_id = ?",
                Long.class, DATASET_ID)).isZero();
    }

    @Test
    void missingIntentInputRefRollsBackPublicationAndWritesNoOutbox() {
        jdbcTemplate.update("""
                UPDATE dataset_write_intent SET input_manifest_ref = '' WHERE write_intent_id = ?
                """, intentId);

        assertThatThrownBy(() -> publicationService.publish(publicationId))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining(MeituanDwsAdsTriggerOutboxWriter.DWS_INPUT_FACTS_INCOMPLETE);

        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM dataset_publication_event_outbox WHERE publication_id = ?",
                Integer.class, publicationId)).isZero();
    }

    @Test
    void otherDatasetsStillProduceNoDwsAdsOutboxRow() {
        // 回归：DWS 写入器只对 DWS 数据集生效，其它数据集（此处用 ODS 身份模拟）不插入。
        String otherDataset = "dataset.example.meituan-order";
        new MeituanDwsAdsTriggerOutboxWriter(jdbcTemplate, objectMapper,
                MeituanDwsAdsTriggerOutboxWriter.DEFAULT_TOPIC)
                .enqueueIfMeituanOrderDws(publicationId, otherDataset, versionId, intentId);

        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM dataset_publication_event_outbox WHERE publication_id = ?",
                Integer.class, publicationId)).isZero();
    }

    private static byte[] digestBytes(String date) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(
                    DwsWindowReference.canonicalWindowJson(date).getBytes(StandardCharsets.UTF_8));
        } catch (Exception exception) {
            throw new IllegalStateException(exception);
        }
    }
}
