package com.mtx.dataplatform.ingestion.source.fuiou;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.time.Instant;

/**
 * 把已解析的富友支付推送映射为平台 Ingestion 内部 JSON。
 *
 * <p>不写入签名值。原文对象放在 {@code structured.payment}（去掉 {@code keySign}）。</p>
 */
public final class FuiouPaymentEventMapper {

    static final int MAPPING_VERSION = 1;

    private final ObjectMapper mapper;

    public FuiouPaymentEventMapper(ObjectMapper mapper) {
        this.mapper = mapper;
    }

    public ObjectNode map(FuiouPaymentPushParser.ParsedCallback parsed, JsonNode originalPayment,
            Instant occurredAt, FuiouSignatureVerifier.Outcome signatureOutcome) {
        ObjectNode root = mapper.createObjectNode();
        root.put("mappingVersion", MAPPING_VERSION);
        root.put("notifyType", "payment-store-push");
        root.put("callbackPath", FuiouPaymentPushParser.CALLBACK_PATH);
        root.put("sourceEventId", parsed.sourceEventId());
        root.put("occurredAt", occurredAt.toString());
        root.put("signatureStatus", signatureOutcome.name());
        root.put("pay_ssn", parsed.paySsn());
        root.put("pay_tm", parsed.payTm());
        root.put("mchnt_cd", parsed.mchntCd());
        root.put("pay_state", parsed.payState());
        root.put("source_pay_ssn", parsed.sourcePaySsn());
        if (parsed.refundTm() != null) {
            root.put("refund_tm", parsed.refundTm());
        } else {
            root.putNull("refund_tm");
        }
        if (parsed.refundAmt() != null) {
            root.put("refund_amt", parsed.refundAmt());
        } else {
            root.putNull("refund_amt");
        }
        root.put("fy_settle", parsed.fySettle() ? "true" : "false");
        root.put("acnt_no_info_list", parsed.acntNoInfoList());
        root.put("pay_amt", parsed.payAmt());
        root.put("order_no", parsed.orderNo());

        ObjectNode fields = root.putObject("fields");
        fields.put("paySsn", parsed.paySsn());
        fields.put("payTm", parsed.payTm());
        fields.put("mchntCd", parsed.mchntCd());
        fields.put("payState", parsed.payState());
        fields.put("sourcePaySsn", parsed.sourcePaySsn());
        fields.put("fySettle", parsed.fySettle());

        ObjectNode structured = root.putObject("structured");
        ObjectNode payment = originalPayment == null || !originalPayment.isObject()
                ? mapper.createObjectNode()
                : originalPayment.deepCopy();
        payment.remove("keySign");
        structured.set("payment", payment);
        root.put("raw_json", payment.toString());
        return root;
    }
}
