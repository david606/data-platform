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

    /**
     * 由 217 入站派生的独立 getOrder 查询任务载荷。
     *
     * <p>与 217 观察载荷隔离：查询 Executor 只认 {@code queryAction=getOrder}。
     * 重复 217 使用同一 {@code sourceEventId}，由独立 sourceId 保证幂等。</p>
     */
    public ObjectNode mapQueryTask(TaobaoCallbackParser.ParsedCallback parsed, String sourceEventId) {
        ObjectNode root = mapper.createObjectNode();
        root.put("queryAction", "getOrder");
        root.put("notifyType", Integer.toString(parsed.type()));
        root.put("sourceEventId", sourceEventId);
        root.put("order_id", parsed.orderId());
        ObjectNode fields = root.putObject("fields");
        fields.put("appId", parsed.appId());
        fields.put("requestId", parsed.requestId());
        fields.put("timestamp", parsed.timestamp());
        return root;
    }

    /**
     * 由退款通知 23/25/33/35/37/39 派生的独立 queryRefundFoodInfos 查询任务载荷。
     *
     * <p>订单号来自 {@code message.orderId}。{@code orderAnchorSourceEventId} 是同订单
     * 已持久化 217 的 sourceEventId。查询 Executor 只认
     * {@code queryAction=queryRefundFoodInfos}。</p>
     */
    public ObjectNode mapRefundFoodQueryTask(TaobaoCallbackParser.ParsedCallback parsed,
            String sourceEventId, String orderAnchorSourceEventId) {
        ObjectNode root = mapper.createObjectNode();
        root.put("queryAction", "queryRefundFoodInfos");
        root.put("notifyType", Integer.toString(parsed.type()));
        root.put("sourceEventId", sourceEventId);
        root.put("order_id", parsed.orderId());
        root.put("orderAnchorSourceEventId", orderAnchorSourceEventId);
        ObjectNode fields = root.putObject("fields");
        fields.put("appId", parsed.appId());
        fields.put("requestId", parsed.requestId());
        fields.put("timestamp", parsed.timestamp());
        return root;
    }
}
