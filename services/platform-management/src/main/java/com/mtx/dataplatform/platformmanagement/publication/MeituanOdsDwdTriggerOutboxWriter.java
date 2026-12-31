package com.mtx.dataplatform.platformmanagement.publication;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.PlatformEventEnvelope;
import com.mtx.dataplatform.contracts.example.OdsMeituanOrderReadModel;
import com.mtx.dataplatform.contracts.example.OdsMeituanOrderRow;
import com.mtx.dataplatform.contracts.ods.OdsRowReference;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * 在 Publication COMMITTED 同一事务中写入美团 441 ODS → DWD 触发 Outbox。
 *
 * <p>其它数据集不插入。Claim 关键字段缺失、无效或 Manifest 成员数量不是 1 时抛异常，
 * 由调用方事务回滚，避免出现 Publication 已 COMMITTED 但没有自动触发 Outbox。</p>
 */
@Component
public class MeituanOdsDwdTriggerOutboxWriter {

    static final String EVENT_TYPE = "dataset.publication.committed";
    static final String DEFAULT_TOPIC = "dp.dataset.publication-committed.v1";
    static final String ODS_CLAIM_FACTS_INCOMPLETE = "ODS_CLAIM_FACTS_INCOMPLETE";

    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;
    private final String topic;

    public MeituanOdsDwdTriggerOutboxWriter(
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

    public void enqueueIfMeituanOrderOds(
            String publicationId, String datasetId, String datasetVersionId, String writeIntentId) {
        if (!OdsMeituanOrderReadModel.DATASET_ID.equals(datasetId)) {
            return;
        }
        OdsClaim claim = loadOdsClaim(writeIntentId, publicationId);
        String odsRowRef = OdsRowReference.format(
                OdsMeituanOrderRow.TABLE_NAME,
                claim.taskId(), claim.attemptId(), claim.fencingToken(), claim.claimGeneration());
        OdsRowReference.parse(odsRowRef, Set.of(OdsMeituanOrderRow.TABLE_NAME));

        Instant now = jdbcTemplate.queryForObject(
                "SELECT UTC_TIMESTAMP(6)", (rs, rowNum) -> rs.getTimestamp(1).toInstant());
        String eventId = UUID.randomUUID().toString();
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("publicationId", publicationId);
        payload.put("datasetId", datasetId);
        payload.put("datasetVersionId", datasetVersionId);
        payload.put("odsRowRef", odsRowRef);
        PlatformEventEnvelope<Map<String, Object>> envelope = new PlatformEventEnvelope<>(
                eventId, EVENT_TYPE, 1, now, now,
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

    private OdsClaim loadOdsClaim(String writeIntentId, String publicationId) {
        OdsClaim claim = jdbcTemplate.query("""
                SELECT wi.task_id, wi.attempt_id, wi.fencing_token, m.claim_generation, m.member_count
                FROM dataset_write_intent wi
                JOIN dataset_output_manifest m ON m.write_intent_id = wi.write_intent_id
                WHERE wi.write_intent_id = ?
                """, rs -> {
            if (!rs.next()) {
                return null;
            }
            return new OdsClaim(
                    rs.getString("task_id"),
                    rs.getString("attempt_id"),
                    rs.getObject("fencing_token", Long.class),
                    rs.getObject("claim_generation", Long.class),
                    rs.getObject("member_count", Long.class));
        }, writeIntentId);
        if (claim == null
                || isBlank(claim.taskId())
                || isBlank(claim.attemptId())
                || claim.fencingToken() == null || claim.fencingToken() < 1L
                || claim.claimGeneration() == null || claim.claimGeneration() < 1L
                || claim.memberCount() == null || claim.memberCount() != 1L) {
            throw new IllegalStateException(ODS_CLAIM_FACTS_INCOMPLETE
                    + ": publicationId=" + publicationId + ", writeIntentId=" + writeIntentId);
        }
        return claim;
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private record OdsClaim(
            String taskId, String attemptId, Long fencingToken, Long claimGeneration, Long memberCount) {
    }
}
