package com.mtx.dataplatform.ingestion.source.fuiou;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.time.Instant;

/**
 * 把已解析的富友订单推送映射为平台 Ingestion 内部 JSON。
 *
 * <p>只输出候选订单头所需观察字段的原文，不复制完整 {@code structured.order}，
 * 不写入签名值、联系人、会员、商品明细等个人信息。</p>
 */
public final class FuiouEventMapper {

    static final int MAPPING_VERSION = 2;

    private final ObjectMapper mapper;

    public FuiouEventMapper(ObjectMapper mapper) {
        this.mapper = mapper;
    }

    public ObjectNode map(FuiouOrderPushParser.ParsedCallback parsed,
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
        root.put("shop_id", parsed.shopId());
        root.put("order_state", parsed.orderState());
        root.put("order_amt", parsed.orderAmt());
        root.put("pay_amt", parsed.payAmt());
        root.put("crt_tm", parsed.crtTm());
        root.put("channel_type", parsed.channelType());
        root.put("pay_ssn", parsed.paySsn());

        ObjectNode fields = root.putObject("fields");
        fields.put("orderNo", parsed.orderNo());
        fields.put("orderType", parsed.orderType());
        fields.put("pushType", parsed.pushType());
        fields.put("recUpdTm", parsed.recUpdTm());
        fields.put("mchntCd", parsed.mchntCd());
        fields.put("shopId", parsed.shopId());
        fields.put("orderState", parsed.orderState());
        fields.put("orderAmt", parsed.orderAmt());
        fields.put("payAmt", parsed.payAmt());
        fields.put("crtTm", parsed.crtTm());
        fields.put("channelType", parsed.channelType());
        fields.put("paySsn", parsed.paySsn());
        return root;
    }
}
