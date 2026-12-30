package com.mtx.dataplatform.ingestion.source.jd;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.time.Instant;

/**
 * 把已解析的京东 newOrder 映射为平台 Ingestion 内部 JSON。
 *
 * <p>根层输出 {@code bill_id}、{@code source_status}、{@code source_timestamp}、
 * {@code message_type}、{@code app_key}、{@code encrypted}。原文放在 {@code structured.param}。
 * 不写入签名值，不映射订单状态。</p>
 */
public final class JdEventMapper {

    static final int MAPPING_VERSION = 1;

    private final ObjectMapper mapper;

    public JdEventMapper(ObjectMapper mapper) {
        this.mapper = mapper;
    }

    public ObjectNode map(JdNewOrderParser.ParsedCallback parsed, JsonNode originalParam,
            Instant occurredAt, JdSignatureVerifier.Outcome signatureOutcome) {
        ObjectNode root = mapper.createObjectNode();
        root.put("mappingVersion", MAPPING_VERSION);
        root.put("notifyType", JdNewOrderParser.MESSAGE_TYPE);
        root.put("callbackPath", JdNewOrderParser.CALLBACK_PATH);
        root.put("sourceEventId", parsed.sourceEventId());
        root.put("occurredAt", occurredAt.toString());
        root.put("signatureStatus", signatureOutcome.name());
        root.put("bill_id", parsed.billId());
        root.put("source_status", parsed.status());
        root.put("source_timestamp", parsed.timestamp());
        root.put("message_type", parsed.messageType());
        root.put("app_key", parsed.appKey());
        root.put("encrypted", parsed.encrypted() ? "true" : "false");

        ObjectNode fields = root.putObject("fields");
        fields.put("billId", parsed.billId());
        fields.put("statusId", parsed.status());
        fields.put("timestamp", parsed.timestamp());
        fields.put("appKey", parsed.appKey());
        fields.put("messageType", parsed.messageType());

        ObjectNode structured = root.putObject("structured");
        JsonNode param = originalParam == null || !originalParam.isObject()
                ? mapper.createObjectNode()
                : originalParam.deepCopy();
        structured.set("param", param);
        return root;
    }

    /**
     * 由 newOrder 入站派生的独立 order/es/query 任务载荷。
     *
     * <p>查询 Executor 只认 {@code queryAction=orderEsQuery}。
     * 重复 newOrder 使用同一 {@code sourceEventId}（sign），由独立 sourceId 保证幂等。</p>
     */
    public ObjectNode mapQueryTask(JdNewOrderParser.ParsedCallback parsed, String sourceEventId) {
        ObjectNode root = mapper.createObjectNode();
        root.put("queryAction", "orderEsQuery");
        root.put("notifyType", JdNewOrderParser.MESSAGE_TYPE);
        root.put("sourceEventId", sourceEventId);
        root.put("order_id", parsed.billId());
        ObjectNode fields = root.putObject("fields");
        fields.put("appKey", parsed.appKey());
        fields.put("requestId", parsed.timestamp());
        fields.put("timestamp", parsed.timestamp());
        return root;
    }
}
