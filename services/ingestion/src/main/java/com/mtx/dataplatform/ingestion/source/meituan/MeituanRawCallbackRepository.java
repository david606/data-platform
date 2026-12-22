package com.mtx.dataplatform.ingestion.source.meituan;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.UUID;

/**
 * 美团原始回调证据的读写。
 *
 * <p><b>为什么原始留存必须先于解析提交</b>：{@code docs/integration/meituan-waimai-ingestion.md}
 * §5 第 1 条要求「原始请求体必须先可靠留存，再进行业务解析；解析失败也不能丢失原始证据」。
 * 因此本仓储的写入独立于 Ingestion 事务：即使后续验签失败或映射失败，原始字节仍在。</p>
 *
 * <p><b>不存 {@code sig} 值</b>：{@code form_params_json} 中的 {@code sig} 置空，
 * 验签结论只通过 {@code signature_status} 表达。原始 {@code raw_body} 是唯一权威证据，
 * 而 {@code raw_body} 里的 {@code sig} 是美团发来的原文，属于必须留存但不得检索的字段。</p>
 */
@Repository
public class MeituanRawCallbackRepository {

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;

    public MeituanRawCallbackRepository(JdbcTemplate jdbc, TransactionTemplate transactions) {
        this.jdbc = jdbc;
        this.transactions = transactions;
    }

    /** 以独立事务留存一条 RECEIVED 状态记录，返回主键。 */
    public String insertReceived(ReceivedCallback callback) {
        String id = UUID.randomUUID().toString();
        transactions.executeWithoutResult(status -> jdbc.update("""
                INSERT INTO ingestion_source_raw_callback (
                    raw_callback_id, source_id, source_instance_id, notify_type, business_key,
                    request_uri, content_type, raw_body, body_sha256, form_params_json,
                    signature_status, parse_status, received_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, NULL, 'SKIPPED', 'RECEIVED', ?)
                """, id, callback.sourceId(), callback.sourceInstanceId(), callback.notifyType(),
                callback.businessKey(), callback.requestUri(), callback.contentType(),
                callback.rawBody(), callback.bodySha256(), java.sql.Timestamp.from(callback.receivedAt())));
        return id;
    }

    /** 验签/解析结论回填。不改写 {@code raw_body}。 */
    public void markOutcome(String rawCallbackId, MeituanSignatureVerifier.Outcome signatureOutcome,
            String signatureStatus, String parseStatus, String formParamsJson,
            String businessKey, String sourceInstanceId, String failureCode) {
        jdbc.update("""
                UPDATE ingestion_source_raw_callback
                SET signature_status = ?, parse_status = ?, form_params_json = ?,
                    business_key = COALESCE(?, business_key),
                    source_instance_id = COALESCE(?, source_instance_id),
                    failure_code = ?
                WHERE raw_callback_id = ?
                """, signatureStatus, parseStatus, formParamsJson, businessKey, sourceInstanceId,
                failureCode, rawCallbackId);
    }

    /** Ingestion 提交成功后回填关联 ID。 */
    public void markIngested(String rawCallbackId, String ingestionId) {
        jdbc.update("""
                UPDATE ingestion_source_raw_callback
                SET parse_status = 'INGESTED', ingestion_id = ?, failure_code = NULL
                WHERE raw_callback_id = ?
                """, ingestionId, rawCallbackId);
    }

    /** 按业务键与回调类型读取原始证据（验收断言用）。 */
    public Evidence find(String businessKey, String notifyType) {
        return jdbc.query("""
                SELECT raw_callback_id, source_id, source_instance_id, notify_type, business_key,
                       raw_body, body_sha256, form_params_json, signature_status, parse_status,
                       ingestion_id, failure_code
                FROM ingestion_source_raw_callback
                WHERE business_key = ? AND notify_type = ?
                ORDER BY received_at DESC LIMIT 1
                """, rs -> rs.next() ? new Evidence(
                rs.getString("raw_callback_id"), rs.getString("source_id"),
                rs.getString("source_instance_id"), rs.getString("notify_type"),
                rs.getString("business_key"), rs.getBytes("raw_body"),
                rs.getString("body_sha256"), rs.getString("form_params_json"),
                rs.getString("signature_status"), rs.getString("parse_status"),
                rs.getString("ingestion_id"), rs.getString("failure_code")) : null,
                businessKey, notifyType);
    }

    /** 待写入的原始回调。{@code sourceInstanceId} / {@code businessKey} 在解析前可能为 null。 */
    public record ReceivedCallback(String sourceId, String sourceInstanceId, String notifyType,
            String businessKey, String requestUri, String contentType, byte[] rawBody,
            String bodySha256, Instant receivedAt) {
    }

    /** 已留存的原始证据视图。 */
    public record Evidence(String rawCallbackId, String sourceId, String sourceInstanceId,
            String notifyType, String businessKey, byte[] rawBody, String bodySha256,
            String formParamsJson, String signatureStatus, String parseStatus,
            String ingestionId, String failureCode) {
    }
}
