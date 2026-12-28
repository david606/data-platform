package com.mtx.dataplatform.ingestion.source.fuiou;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.time.Instant;

/**
 * 把已解析的富友订单推送映射为平台 Ingestion 内部 JSON。
 *
 * <p>根层输出 {@code order_no}、{@code order_type}、{@code push_type}、{@code rec_upd_tm}、
 * {@code mchnt_cd}。原文对象放在 {@code structured.order}。不写入签名值。</p>
 */
public final class FuiouEventMapper {

    static final int MAPPING_VERSION = 1;

    private final ObjectMapper mapper;

    public FuiouEventMapper(ObjectMapper mapper) {
        this.mapper = mapper;
    }

    public ObjectNode map(FuiouOrderPushParser.ParsedCallback parsed, JsonNode originalOrder,
            Instant occurredAt, FuiouSignatureVerifier.Outcome signatureOutcome) {
        ObjectNode root = mapper.createObjectNode();
        root.put("mappingVersion", MAPPING_VERSION);
        root.put("notifyType", "order-store-push");
        root.put("callbackPath", FuiouOrderPushParser.CALLBACK_PATH);
        root.put("sourceEventId", parsed.sourceEventId());
        root.put("occurredAt", occurredAt.toString());
        root.put("signatureStatus", signatureOutcome.name());
        root.put("order_no", parsed.orderNo());
        root.put("order_type", parsed.orderType());
        root.put("push_type", parsed.pushType());
        root.put("rec_upd_tm", parsed.recUpdTm());
        root.put("mchnt_cd", parsed.mchntCd());

        ObjectNode fields = root.putObject("fields");
        fields.put("orderNo", parsed.orderNo());
        fields.put("orderType", parsed.orderType());
        fields.put("pushType", parsed.pushType());
        fields.put("recUpdTm", parsed.recUpdTm());
        fields.put("mchntCd", parsed.mchntCd());

        ObjectNode structured = root.putObject("structured");
        ObjectNode order = originalOrder == null || !originalOrder.isObject()
                ? mapper.createObjectNode()
                : originalOrder.deepCopy();
        order.remove("keySign");
        structured.set("order", order);
        return root;
    }
}
