package com.mtx.dataplatform.ingestion.source.taobao;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.time.Instant;

/**
 * 把已解析的淘宝 217 回调映射为平台 Ingestion 所需的内部 JSON object。
 *
 * <p>根层输出 {@code order_id}，供下游 Executor 直接读取。{@code message} 原文保留在
 * {@code fields}，二次解析结果放在 {@code structured.message}。不写入签名值。</p>
 */
public final class TaobaoEventMapper {

    static final int MAPPING_VERSION = 1;

    private final ObjectMapper mapper;

    public TaobaoEventMapper(ObjectMapper mapper) {
        this.mapper = mapper;
    }

    public ObjectNode map(TaobaoCallbackParser.ParsedCallback parsed, String sourceEventId,
            Instant occurredAt, TaobaoSignatureVerifier.Outcome signatureOutcome) {
        ObjectNode root = mapper.createObjectNode();
        root.put("mappingVersion", MAPPING_VERSION);
        root.put("notifyType", Integer.toString(parsed.type()));
        root.put("callbackPath", "order-effective");
        root.put("sourceEventId", sourceEventId);
        root.put("occurredAt", occurredAt.toString());
        root.put("signatureStatus", signatureOutcome.name());
        root.put("order_id", parsed.orderId());

        ObjectNode fields = root.putObject("fields");
        fields.put("type", Integer.toString(parsed.type()));
        fields.put("appId", parsed.appId());
        fields.put("timestamp", parsed.timestamp());
        fields.put("requestId", parsed.requestId());
        fields.put("message", parsed.messageJson());

        ObjectNode structured = root.putObject("structured");
        structured.set("message", parsed.message());
        return root;
    }
}
