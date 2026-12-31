package com.mtx.dataplatform.platformmanagement.publication;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.example.DwdMeituanOrderReadModel;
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
 * DWD Publication COMMITTED 必须在<b>同一事务</b>写入 DIM 触发 Outbox。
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
class MeituanDwdDimTriggerPublicationIntegrationTest {

    private static final byte[] HASH = new byte[32];
    private static final String DATASET_ID = DwdMeituanOrderReadModel.DATASET_ID;
    private static final String ODS_ROW_REF =
            "ods-row://ods_meituan_order/5f972a9b0fcd466f8bf94f262fd69644/4a4044c5a81b46ddb063a9b0536f72a8/1/1";

    @Autowired private DatasetPublicationService publicationService;
    @Autowired private PublishedPointerRepository pointerRepository;
    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private ObjectMapper objectMapper;

    private String intentId;
    private String manifestId;
    private String validationRunId;
    private String versionId;
    private String publicationId;

    @BeforeEach
    void createPreparedDwdPublication() {
        String suffix = UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        intentId = "dwd-dim-intent-" + suffix;
        manifestId = "dwd-dim-manifest-" + suffix;
        validationRunId = "dwd-dim-validation-" + suffix;
        versionId = "dwd-dim-version-" + suffix;
        publicationId = "dwd-dim-publication-" + suffix;

        jdbcTemplate.update("DELETE FROM dataset_publication_event_outbox WHERE publication_id LIKE 'dwd-dim-publication-%'");
        jdbcTemplate.update("DELETE FROM dataset_published_pointer WHERE dataset_id = ?", DATASET_ID);
        jdbcTemplate.update("DELETE FROM dataset_publication WHERE dataset_id = ?", DATASET_ID);
        jdbcTemplate.update("DELETE FROM dataset_version WHERE dataset_id = ?", DATASET_ID);

        PointerInitializationResult pointer = pointerRepository.initialize(DATASET_ID);
        assertThat(pointer.pointer().pointerRevision()).isZero();

        // 关键前置：Intent 的 input_manifest_ref/digest 就是 DWD 发布时登记的输入事实，
        // 下游 DIM 任务必须原样继承这一对值（DIM 执行器读的就是这条 ODS 行）。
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
                    'meituan-dwd-dim-trigger-test', ?, ?,
                    'pipeline', 'v1', ?, ?,
                    'contract', 'v1', 'schema-v1', ?,
                    0, NULL, NULL, 'PUBLISHING', 4, UTC_TIMESTAMP(6), UTC_TIMESTAMP(6)
                )
                """, intentId, DATASET_ID, "dwd-task-" + suffix, "dwd-attempt-" + suffix,
                intentId, HASH, ODS_ROW_REF, digestBytes(ODS_ROW_REF), HASH);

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
                    ?, ?, 'object-1', 'dwd-meituan-order', 'TABLE',
                    'doris://data_platform_poc/dwd_meituan_order/t/a/1/1', 'object-version-1', ?,
                    ?, 1, 128, UTC_TIMESTAMP(6)
                )
                """, "dwd-dim-object-" + suffix, manifestId, HASH, HASH);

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
                    'meituan-dwd-dim-trigger-test', UTC_TIMESTAMP(6), UTC_TIMESTAMP(6)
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
                              'meituan-dwd-dim-trigger-test', UTC_TIMESTAMP(6))
                    """,
                    "dwd-dim-intent-audit-" + suffix + "-" + i,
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
    void committingDwdPublicationWritesExactlyOneDimTriggerEventInSameTransaction() throws Exception {
        var result = publicationService.publish(publicationId);

        assertThat(result.publicationId()).isEqualTo(publicationId);
        assertThat(outboxCount()).isEqualTo(1);

        JsonNode event = outboxEvent();
        assertThat(event.path("eventType").asText()).isEqualTo("dataset.publication.committed");
        // v3：DWD→DIM 专用载荷版本，与 v1(ODS→DWD)、v2(DWS→ADS) 并存。
        assertThat(event.path("schemaVersion").asInt()).isEqualTo(3);
        assertThat(event.path("correlationId").asText()).isEqualTo(publicationId);
        assertThat(event.path("subject").asText()).isEqualTo("publication/" + publicationId);

        JsonNode payload = event.path("payload");
        assertThat(payload.path("publicationId").asText()).isEqualTo(publicationId);
        assertThat(payload.path("datasetId").asText()).isEqualTo(DATASET_ID);
        assertThat(payload.path("datasetVersionId").asText()).isEqualTo(versionId);
        // 输入事实原样继承：DIM 执行器读的就是这条 ODS 行。
        assertThat(payload.path("odsRowRef").asText()).isEqualTo(ODS_ROW_REF);
        assertThat(payload.path("inputManifestDigest").asText())
                .isEqualTo(HexFormat.of().formatHex(sha256(ODS_ROW_REF.getBytes(StandardCharsets.UTF_8))));
    }

    @Test
    void repeatedPublishDoesNotAppendSecondOutboxRow() {
        publicationService.publish(publicationId);
        var again = publicationService.publish(publicationId);

        assertThat(again.publicationId()).isEqualTo(publicationId);
        assertThat(outboxCount()).isEqualTo(1);
    }

    @Test
    void invalidInputRowReferenceRollsBackWholePublicationAndWritesNoOutboxRow() {
        // 输入引用不是 ods_meituan_order 的合法 ods-row：必须失败关闭，
        // Publication 保持 PREPARED，且不留下任何 Outbox 行。
        jdbcTemplate.update("""
                UPDATE dataset_write_intent SET input_manifest_ref = ? WHERE write_intent_id = ?
                """, "ods-row://ods_taobao_shangou_order/t/a/1/1", intentId);

        assertThatThrownBy(() -> publicationService.publish(publicationId))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("DWD_INPUT_ROW_REFERENCE_INVALID");

        assertThat(outboxCount()).isZero();
        assertThat(jdbcTemplate.queryForObject(
                "SELECT status FROM dataset_publication WHERE publication_id = ?",
                String.class, publicationId)).isEqualTo("PREPARED");
        assertThat(jdbcTemplate.queryForObject(
                "SELECT content_state FROM dataset_version WHERE dataset_version_id = ?",
                String.class, versionId)).isEqualTo("PREPARED");
    }

    @Test
    void missingInputDigestRollsBackWholePublicationAndWritesNoOutboxRow() {
        // 摘要列不可为空，因此用 31 字节（非 32）无法写入；改为把 ref 清空来验证事实不完整。
        jdbcTemplate.update("""
                UPDATE dataset_write_intent SET input_manifest_ref = '' WHERE write_intent_id = ?
                """, intentId);

        assertThatThrownBy(() -> publicationService.publish(publicationId))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("DWD_INPUT_FACTS_INCOMPLETE");

        assertThat(outboxCount()).isZero();
        assertThat(jdbcTemplate.queryForObject(
                "SELECT status FROM dataset_publication WHERE publication_id = ?",
                String.class, publicationId)).isEqualTo("PREPARED");
    }

    @Test
    void dwdPublicationDoesNotProduceOdsOrDwsTriggerEvents() throws Exception {
        // 三个写入器按 datasetId 互斥：DWD 发布只产生一条 v3 事件，不能串到 ODS→DWD 或 DWS→ADS。
        publicationService.publish(publicationId);

        assertThat(outboxCount()).isEqualTo(1);
        assertThat(outboxEvent().path("schemaVersion").asInt()).isEqualTo(3);
    }

    private int outboxCount() {
        return jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM dataset_publication_event_outbox WHERE publication_id = ?",
                Integer.class, publicationId);
    }

    private JsonNode outboxEvent() throws Exception {
        String payload = jdbcTemplate.queryForObject(
                "SELECT event_payload FROM dataset_publication_event_outbox WHERE publication_id = ?",
                String.class, publicationId);
        return objectMapper.readTree(payload);
    }

    private static byte[] digestBytes(String ref) {
        return sha256(ref.getBytes(StandardCharsets.UTF_8));
    }

    private static byte[] sha256(byte[] bytes) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(bytes);
        } catch (Exception exception) {
            throw new IllegalStateException(exception);
        }
    }
}
