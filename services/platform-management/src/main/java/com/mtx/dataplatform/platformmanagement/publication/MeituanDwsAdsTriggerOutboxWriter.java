package com.mtx.dataplatform.platformmanagement.publication;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.PlatformEventEnvelope;
import com.mtx.dataplatform.contracts.example.DwsMeituanOrderStatusDailyReadModel;
import com.mtx.dataplatform.contracts.window.DwsWindowReference;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * 在 DWS Publication COMMITTED 的<b>同一事务</b>中写入 ADS 触发 Outbox。
 *
 * <p><b>为什么必须同事务</b>：若先提交 Publication 再单独写 Outbox，两步之间崩溃会留下
 * 「已 COMMITTED 但永远没有下游任务」的静默断链 —— 发布成功与事件生成必须是同一个原子事实。
 * 因此本类只被 {@code DatasetPublicationService#publishInTransaction} 调用，
 * 异常一律上抛让整个发布事务回滚（Publication 保持 PREPARED，可安全重试）。</p>
 *
 * <p><b>输入事实来源（不得重新推导）</b>：{@code inputManifestRef} 与 {@code inputManifestDigest}
 * 直接读取 {@code dataset_write_intent} 的同名列 —— 那是 DWS 任务创建时固定的输入事实，
 * 也是 DWS 发布时登记的输入事实。这里<b>不</b>从 Task Control 反查、不按日期重新拼装、
 * 不重算摘要，避免出现「发布用的输入」与「下游任务用的输入」两份不同事实。</p>
 *
 * <p><b>为什么还要再校验一次窗口引用</b>：数据库里的字符串可能被人工修补或由历史版本写入。
 * 本类在写入前用既有 {@link DwsWindowReference} 规则重新解析 ref 并重算 version，
 * 与库中 digest 不一致即失败关闭 —— 宁可发布回滚，也不向下游投递一个无法被执行器接受的输入。</p>
 *
 * <p><b>只处理 DWS 一个数据集</b>：其它数据集直接返回，不插入任何行。
 * ODS→DWD 的触发由 {@link MeituanOdsDwdTriggerOutboxWriter} 负责，两者互斥，
 * 同一个 Publication 不会产生两条 Outbox 行（表上还有 {@code uq_publication_event_outbox_publication} 兜底）。</p>
 */
@Component
public class MeituanDwsAdsTriggerOutboxWriter {

    static final String EVENT_TYPE = "dataset.publication.committed";
    static final String DEFAULT_TOPIC = "dp.dataset.publication-committed.v1";

    /**
     * 载荷版本：与 ODS→DWD 的 v1 并存。
     *
     * <p>v1 的 {@code odsRowRef} 是「按 Claim 四元组读恰好一行」的输入；DWS 的输入是
     * 「一个统计窗口」，两者字段集合不同。按事件契约的不可变版本规则，
     * 结构变化必须新建 schemaVersion 而不是扩展 v1，因此这里固定为 2。
     * 同一 Topic 内由消费者按 {@code schemaVersion} 分支，Topic 主版本不变。</p>
     */
    static final int SCHEMA_VERSION = 2;

    static final String DWS_INPUT_FACTS_INCOMPLETE = "DWS_INPUT_FACTS_INCOMPLETE";
    static final String DWS_INPUT_MANIFEST_DIGEST_INVALID = "DWS_INPUT_MANIFEST_DIGEST_INVALID";
    static final String DWS_WINDOW_DIGEST_MISMATCH = "DWS_WINDOW_DIGEST_MISMATCH";

    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;
    private final String topic;

    public MeituanDwsAdsTriggerOutboxWriter(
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

    public void enqueueIfMeituanOrderDws(
            String publicationId, String datasetId, String datasetVersionId, String writeIntentId) {
        if (!DwsMeituanOrderStatusDailyReadModel.DATASET_ID.equals(datasetId)) {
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
        payload.put("inputManifestRef", facts.inputManifestRef());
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
     * 读取并校验 DWS 发布意图固定的输入事实。
     *
     * <p>三重校验缺一不可：列非空、ref 符合 {@link DwsWindowReference} 规则、
     * 库中 digest 等于该窗口描述重算的摘要。任一条不成立都抛异常，
     * 由调用方事务回滚 —— 不允许「发布成功但没有可执行的输入」。</p>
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
            throw new IllegalStateException(DWS_INPUT_FACTS_INCOMPLETE
                    + ": publicationId=" + publicationId + ", writeIntentId=" + writeIntentId);
        }

        final DwsWindowReference window;
        try {
            window = DwsWindowReference.parse(raw.inputManifestRef());
        } catch (IllegalArgumentException exception) {
            throw new IllegalStateException(DWS_INPUT_MANIFEST_DIGEST_INVALID
                    + ": publicationId=" + publicationId + ", writeIntentId=" + writeIntentId, exception);
        }
        String expectedDigest = window.version();
        String storedDigest = HexFormat.of().formatHex(raw.inputManifestDigest()).toLowerCase(Locale.ROOT);
        if (!expectedDigest.equals(storedDigest)) {
            // 库里的摘要不是该窗口描述的摘要：下游执行器会拒绝，因此在这里就失败关闭。
            throw new IllegalStateException(DWS_WINDOW_DIGEST_MISMATCH
                    + ": publicationId=" + publicationId + ", writeIntentId=" + writeIntentId);
        }
        return new InputFacts(window.ref(), expectedDigest);
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private record RawInputFacts(String inputManifestRef, byte[] inputManifestDigest) {
    }

    private record InputFacts(String inputManifestRef, String inputManifestDigest) {
    }
}
