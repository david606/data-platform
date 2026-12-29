package com.mtx.dataplatform.ingestion.source.taobao;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * 按订单号查找已提交的淘宝 217 入站记录，作为退款查询任务的订单锚点。
 *
 * <p>权威存储是 {@code ingestion_record}：{@code source_id=taobao-shangou-order}，
 * {@code source_event_id} 格式为 {@code {orderId}:217:{timestamp}}，
 * {@code record_status=ACCEPTED}。该表在 {@code IngestionEventService#ingest}
 * 事务提交后才对其他连接可见。退款通知与 217 并发时，本查询可能读不到尚未提交的 217；
 * 第一阶段不补偿，调用方必须记录原因后正常 ACK。</p>
 */
@Repository
public class TaobaoOrderAnchorRepository {

    private final JdbcTemplate jdbc;
    private final ObjectMapper objectMapper;

    public TaobaoOrderAnchorRepository(JdbcTemplate jdbc, ObjectMapper objectMapper) {
        this.jdbc = jdbc;
        this.objectMapper = objectMapper;
    }

    public OrderAnchor findAccepted217(String orderId) {
        if (orderId == null || orderId.isBlank()) {
            return null;
        }
        return jdbc.query("""
                SELECT ingestion_id, source_event_id, raw_payload
                FROM ingestion_record
                WHERE source_id = ?
                  AND business_event_type = 'ORDER'
                  AND record_status = 'ACCEPTED'
                  AND source_event_id LIKE CONCAT(?, ':217:%') ESCAPE '!'
                ORDER BY received_at DESC, ingestion_id DESC
                LIMIT 8
                """, rs -> {
            while (rs.next()) {
                String sourceEventId = rs.getString("source_event_id");
                if (sourceEventId == null || !sourceEventId.startsWith(orderId + ":217:")) {
                    continue;
                }
                if (!payloadOrderIdMatches(rs.getBytes("raw_payload"), orderId)) {
                    continue;
                }
                return new OrderAnchor(rs.getString("ingestion_id"), sourceEventId);
            }
            return null;
        }, TaobaoCallbackParser.SOURCE_ID, escapeLikeLiteral(orderId));
    }

    /**
     * 订单号允许含 {@code _} / {@code %}；未转义时 {@code LIKE} 会把它们当通配符，
     * 可能扫到其他订单的 217。Java 侧仍用精确前缀和 payload.order_id 二次核验。
     */
    static String escapeLikeLiteral(String value) {
        return value.replace("!", "!!").replace("%", "!%").replace("_", "!_");
    }

    private boolean payloadOrderIdMatches(byte[] rawPayload, String orderId) {
        if (rawPayload == null || rawPayload.length == 0) {
            return false;
        }
        try {
            JsonNode node = objectMapper.readTree(rawPayload);
            return node != null && orderId.equals(node.path("order_id").asText());
        } catch (Exception ignored) {
            return false;
        }
    }

    public record OrderAnchor(String ingestionId, String sourceEventId) {
    }
}
