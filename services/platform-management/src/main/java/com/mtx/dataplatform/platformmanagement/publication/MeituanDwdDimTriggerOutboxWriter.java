package com.mtx.dataplatform.platformmanagement.publication;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.PlatformEventEnvelope;
import com.mtx.dataplatform.contracts.example.DwdMeituanOrderReadModel;
import com.mtx.dataplatform.contracts.example.OdsMeituanOrderRow;
import com.mtx.dataplatform.contracts.ods.OdsRowReference;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * 在 DWD Publication COMMITTED 的<b>同一事务</b>中写入 DIM 触发 Outbox。
 *
 * <p><b>为什么必须同事务</b>：若先提交 Publication 再单独写 Outbox，两步之间崩溃会留下
 * 「DWD 已 COMMITTED 但永远没有 DIM 任务」的静默断链。因此本类只被
 * {@code DatasetPublicationService#publishInTransaction} 调用，异常一律上抛让整个发布事务回滚
 * （Publication 保持 PREPARED，可安全重试）。</p>
 *
 * <p><b>输入事实来源（不得重新推导）</b>：{@code odsRowRef} 与 {@code inputManifestDigest}
 * 直接读取 {@code dataset_write_intent} 的 {@code input_manifest_ref} /
 * {@code input_manifest_digest} —— 那是 DWD 任务创建时固定的输入事实，也是 DWD 发布时登记的
 * 输入事实。这里<b>不</b>从 Task Control 反查、不按 Claim 四元组重新拼装、不重算摘要。</p>
 *
 * <p><b>为什么 DIM 的输入就是 DWD 的输入（已核验，非推断）</b>：
 * {@code MeituanOrderStatusDimExecutor} 只接受恰好一个输入，且由 {@code OdsRowInputResolver}
 * 解析 {@code ods-row://ods_meituan_order/{taskId}/{attemptId}/{fencingToken}/{claimGeneration}}，
 * 读取该 Claim 定位的<b>一条 ODS 物理行</b>；它只从中取 {@code raw_status} 与来源追溯字段，
 * 不使用任何 DWD 物理行或 DWD Manifest。因此 DWD 发布登记的 {@code input_manifest_ref}
 * 恰好就是 DIM 执行器可接受的输入，直接把这一对值下传即可，无需另建映射。</p>
 *
 * <p><b>摘要语义（两种合法形态，已核验）</b>：{@code OdsRowInputResolver} 接受
 * 「ODS 行内容 SHA-256」<b>或</b>「{@code sha256(odsRowRef)} 身份钉」。Dev 真实数据中两者都存在
 * （8 条 DWD 意图里 6 条是身份钉、2 条是内容摘要）。因此本类只校验摘要形态
 * （64 位小写十六进制）并原样下传，<b>不</b>擅自断言它必须等于其中某一种 —— 否则会把一条
 * 已被 Worker 接受的合法输入误判为非法，从而错误地回滚一次本可成功的发布。</p>
 *
 * <p><b>只处理 DWD 一个数据集</b>：其它数据集直接返回，不插入任何行。
 * ODS→DWD、DWS→ADS 的触发由各自的写入器负责，三者按 datasetId 互斥；
 * 表上还有 {@code uq_publication_event_outbox_publication} 兜底。</p>
 */
@Component
public class MeituanDwdDimTriggerOutboxWriter {

    static final String EVENT_TYPE = "dataset.publication.committed";
    static final String DEFAULT_TOPIC = "dp.dataset.publication-committed.v1";

    /**
     * 载荷版本：与 ODS→DWD 的 v1、DWS→ADS 的 v2 并存。
     *
     * <p>v1 只有 {@code odsRowRef}，没有摘要；v2 是 {@code dws-window://} 窗口形态。
     * DIM 触发既需要 v1 的 ODS 行引用（执行器输入），又需要上游登记的摘要（可追溯证据），
     * 字段集合与两者都不同，按事件契约的不可变版本规则必须新建 schemaVersion，因此固定为 3。
     * 同一 Topic 内由消费者按 {@code schemaVersion} 分支，Topic 主版本不变。</p>
     */
    static final int SCHEMA_VERSION = 3;

    static final String DWD_INPUT_FACTS_INCOMPLETE = "DWD_INPUT_FACTS_INCOMPLETE";
    static final String DWD_INPUT_ROW_REFERENCE_INVALID = "DWD_INPUT_ROW_REFERENCE_INVALID";
    static final String DWD_INPUT_DIGEST_INVALID = "DWD_INPUT_DIGEST_INVALID";

    private static final Set<String> ALLOWED_ODS_TABLES = Set.of(OdsMeituanOrderRow.TABLE_NAME);

    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;
    private final String topic;

    public MeituanDwdDimTriggerOutboxWriter(
            JdbcTemplate jdbcTemplate,
            ObjectMapper objectMapper,
            @Value("${platform.publication.committed-outbox.topic:" + DEFAULT_TOPIC + "}") String topic) {
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
        if (topic == null || topic.isBlank()) {
            throw new IllegalArgumentException("platform.publication.committed-outbox.topic must not be blank");
        }
        this.topic = topic;
    }

    public void enqueueIfMeituanOrderDwd(
            String publicationId, String datasetId, String datasetVersionId, String writeIntentId) {
        if (!DwdMeituanOrderReadModel.DATASET_ID.equals(datasetId)) {
            return;
        }
        InputFacts facts = loadInputFacts(writeIntentId, publicationId);

        Instant now = jdbcTemplate.queryForObject(
                "SELECT UTC_TIMESTAMP(6)", (rs, rowNum) -> rs.getTimestamp(1).toInstant());
        String eventId = UUID.randomUUID().toString();
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("publicationId", publicationId);
        payload.put("datasetId", datasetId);
        payload.put("datasetVersionId", datasetVersionId);
        payload.put("odsRowRef", facts.odsRowRef());
        payload.put("inputManifestDigest", facts.inputManifestDigest());
        PlatformEventEnvelope<Map<String, Object>> envelope = new PlatformEventEnvelope<>(
                eventId, EVENT_TYPE, SCHEMA_VERSION, now, now,
                "platform-management", "publication/" + publicationId,
                publicationId, null, payload);
        final String serialized;
        try {
            serialized = objectMapper.writeValueAsString(envelope);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("PUBLICATION_COMMITTED_EVENT_SERIALIZATION_FAILED", exception);
        }
        jdbcTemplate.update("""
                INSERT INTO dataset_publication_event_outbox (
                    event_id, publication_id, topic, kafka_key, correlation_id, event_payload,
                    delivery_status, attempt_count, next_attempt_at, created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, 'PENDING', 0, UTC_TIMESTAMP(6), UTC_TIMESTAMP(6), UTC_TIMESTAMP(6))
                """, eventId, publicationId, topic, publicationId, publicationId, serialized);
    }

    /**
     * 读取并校验 DWD 发布意图固定的输入事实。
     *
     * <p>三重校验缺一不可：列非空、ref 符合 {@link OdsRowReference} 规则且表名在白名单内、
     * 摘要为 64 位小写十六进制。任一条不成立都抛异常，由调用方事务回滚 ——
     * 不允许「DWD 发布成功但没有可执行的 DIM 输入」。</p>
     */
    private InputFacts loadInputFacts(String writeIntentId, String publicationId) {
        RawInputFacts raw = jdbcTemplate.query("""
                SELECT input_manifest_ref, input_manifest_digest
                FROM dataset_write_intent
                WHERE write_intent_id = ?
                """, rs -> {
            if (!rs.next()) {
                return null;
            }
            return new RawInputFacts(
                    rs.getString("input_manifest_ref"),
                    rs.getBytes("input_manifest_digest"));
        }, writeIntentId);
        if (raw == null || isBlank(raw.inputManifestRef())
                || raw.inputManifestDigest() == null || raw.inputManifestDigest().length != 32) {
            throw new IllegalStateException(DWD_INPUT_FACTS_INCOMPLETE
                    + ": publicationId=" + publicationId + ", writeIntentId=" + writeIntentId);
        }

        final OdsRowReference rowReference;
        try {
            rowReference = OdsRowReference.parse(raw.inputManifestRef(), ALLOWED_ODS_TABLES);
        } catch (IllegalArgumentException exception) {
            throw new IllegalStateException(DWD_INPUT_ROW_REFERENCE_INVALID
                    + ": publicationId=" + publicationId + ", writeIntentId=" + writeIntentId, exception);
        }
        String digest = HexFormat.of().formatHex(raw.inputManifestDigest()).toLowerCase(Locale.ROOT);
        if (!digest.matches("[0-9a-f]{64}")) {
            throw new IllegalStateException(DWD_INPUT_DIGEST_INVALID
                    + ": publicationId=" + publicationId + ", writeIntentId=" + writeIntentId);
        }
        return new InputFacts(rowReference.toString(), digest);
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private record RawInputFacts(String inputManifestRef, byte[] inputManifestDigest) {
    }

    private record InputFacts(String odsRowRef, String inputManifestDigest) {
    }
}
