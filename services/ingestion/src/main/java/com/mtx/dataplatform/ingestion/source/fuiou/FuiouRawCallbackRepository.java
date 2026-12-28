package com.mtx.dataplatform.ingestion.source.fuiou;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.UUID;

/**
 * 富友订单推送原始回调证据。
 *
 * <p>复用既有 {@code ingestion_source_raw_callback} 表。验签失败也会留下证据行，
 * 但不得进入 {@code ingestion_record}（原文 Storage）。</p>
 */
@Repository
public class FuiouRawCallbackRepository {

    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;

    public FuiouRawCallbackRepository(JdbcTemplate jdbc, TransactionTemplate transactions) {
        this.jdbc = jdbc;
        this.transactions = transactions;
    }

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

    public void markOutcome(String rawCallbackId, String signatureStatus, String parseStatus,
            String paramsJson, String businessKey, String sourceInstanceId, String failureCode) {
        jdbc.update("""
                UPDATE ingestion_source_raw_callback
                SET signature_status = ?, parse_status = ?, form_params_json = ?,
                    business_key = COALESCE(?, business_key),
                    source_instance_id = COALESCE(?, source_instance_id),
                    failure_code = ?
                WHERE raw_callback_id = ?
                """, signatureStatus, parseStatus, paramsJson, businessKey, sourceInstanceId,
                failureCode, rawCallbackId);
    }

    public void markIngested(String rawCallbackId, String ingestionId) {
        jdbc.update("""
                UPDATE ingestion_source_raw_callback
                SET parse_status = 'INGESTED', ingestion_id = ?, failure_code = NULL
                WHERE raw_callback_id = ?
                """, ingestionId, rawCallbackId);
    }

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

    public record ReceivedCallback(String sourceId, String sourceInstanceId, String notifyType,
            String businessKey, String requestUri, String contentType, byte[] rawBody,
            String bodySha256, Instant receivedAt) {
    }

    public record Evidence(String rawCallbackId, String sourceId, String sourceInstanceId,
            String notifyType, String businessKey, byte[] rawBody, String bodySha256,
            String formParamsJson, String signatureStatus, String parseStatus,
            String ingestionId, String failureCode) {
    }
}
