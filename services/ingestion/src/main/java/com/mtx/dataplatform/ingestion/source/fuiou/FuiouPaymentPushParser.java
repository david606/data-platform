package com.mtx.dataplatform.ingestion.source.fuiou;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.ResolverStyle;
import java.util.regex.Pattern;

/**
 * 解析富友支付推送 JSON。
 *
 * <p>必填字段来自支付契约：{@code paySsn}、{@code payTm}、{@code mchntCd}、{@code keySign}、
 * {@code payState}、{@code sourcePaySsn}（允许空串）、{@code fySettle}、{@code acntNoInfoList}。
 * 不把 {@code payState} 映射为到账或退款完成事实。</p>
 */
public final class FuiouPaymentPushParser {

    public static final String SOURCE_ID = "fuiou-payment-push";
    public static final String CALLBACK_PATH = "/payment/store-push";

    private static final Pattern IDENTIFIER = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._:-]{0,127}");
    private static final DateTimeFormatter PAY_TM = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss")
            .withResolverStyle(ResolverStyle.STRICT);
    private static final ZoneId SHANGHAI = ZoneId.of("Asia/Shanghai");

    private final ObjectMapper mapper;

    public FuiouPaymentPushParser(ObjectMapper mapper) {
        this.mapper = mapper;
    }

    public ParsedCallback parse(byte[] rawBody) {
        if (rawBody == null || rawBody.length == 0) {
            throw new FuiouProtocolException("FUIOU_PAYLOAD_EMPTY");
        }
        final JsonNode root;
        try {
            root = mapper.readTree(rawBody);
        } catch (Exception exception) {
            throw new FuiouProtocolException("FUIOU_PAYLOAD_INVALID_JSON", exception);
        }
        if (root == null || !root.isObject()) {
            throw new FuiouProtocolException("FUIOU_PAYLOAD_OBJECT_REQUIRED");
        }

        String paySsn = requiredNonBlank(root, "paySsn", "FUIOU_PAY_SSN_MISSING");
        String payTm = requiredNonBlank(root, "payTm", "FUIOU_PAY_TM_MISSING");
        String mchntCd = requiredNonBlank(root, "mchntCd", "FUIOU_MCHNT_CD_MISSING");
        String keySign = requiredNonBlank(root, "keySign", "FUIOU_KEY_SIGN_MISSING");
        String payState = requiredNonBlank(root, "payState", "FUIOU_PAY_STATE_MISSING");
        String sourcePaySsn = requiredPresentText(root, "sourcePaySsn", "FUIOU_SOURCE_PAY_SSN_MISSING");
        JsonNode fySettleNode = root.get("fySettle");
        if (fySettleNode == null || fySettleNode.isNull() || !fySettleNode.isBoolean()) {
            throw new FuiouProtocolException("FUIOU_FY_SETTLE_INVALID");
        }
        JsonNode accounts = root.get("acntNoInfoList");
        if (accounts == null || !accounts.isArray()) {
            throw new FuiouProtocolException("FUIOU_ACNT_NO_INFO_LIST_INVALID");
        }
        JsonNode payAmt = root.get("payAmt");
        if (payAmt == null || payAmt.isNull() || !payAmt.isValueNode()) {
            throw new FuiouProtocolException("FUIOU_PAY_AMT_MISSING");
        }
        JsonNode orderNo = root.get("orderNo");
        if (orderNo == null || orderNo.isNull() || !orderNo.isValueNode()) {
            throw new FuiouProtocolException("FUIOU_ORDER_NO_MISSING");
        }

        requireIdentifier(paySsn, "FUIOU_PAY_SSN_INVALID");
        requireIdentifier(mchntCd, "FUIOU_MCHNT_CD_INVALID");
        requireIdentifier(keySign, "FUIOU_KEY_SIGN_INVALID");
        if (!sourcePaySsn.isEmpty()) {
            requireIdentifier(sourcePaySsn, "FUIOU_SOURCE_PAY_SSN_INVALID");
        }

        Instant occurredAt;
        try {
            occurredAt = parsePayTm(payTm);
        } catch (RuntimeException exception) {
            throw new FuiouProtocolException("FUIOU_PAY_TM_INVALID", exception);
        }

        String refundTm = optionalScalarText(root, "refundTm");
        String refundAmt = optionalScalarText(root, "refundAmt");
        return new ParsedCallback(
                paySsn, payTm, mchntCd, keySign, payState, sourcePaySsn,
                fySettleNode.booleanValue(), accounts.toString(),
                payAmt.asText(), orderNo.asText(), refundTm, refundAmt, occurredAt);
    }

    public String bestEffortPaySsn(byte[] rawBody) {
        try {
            JsonNode root = mapper.readTree(rawBody);
            return root == null ? null : optionalScalarText(root, "paySsn");
        } catch (Exception ignored) {
            return null;
        }
    }

    public String bestEffortMchntCd(byte[] rawBody) {
        try {
            JsonNode root = mapper.readTree(rawBody);
            return root == null ? null : optionalScalarText(root, "mchntCd");
        } catch (Exception ignored) {
            return null;
        }
    }

    static Instant parsePayTm(String rawValue) {
        LocalDateTime local = LocalDateTime.parse(rawValue.trim(), PAY_TM);
        return local.atZone(SHANGHAI).toInstant();
    }

    private static String requiredNonBlank(JsonNode node, String field, String missingCode) {
        String value = optionalScalarText(node, field);
        if (value == null) {
            throw new FuiouProtocolException(missingCode);
        }
        return value;
    }

    private static String requiredPresentText(JsonNode node, String field, String missingCode) {
        if (!node.has(field) || node.get(field).isNull()) {
            throw new FuiouProtocolException(missingCode);
        }
        JsonNode value = node.get(field);
        if (!value.isValueNode()) {
            throw new FuiouProtocolException(missingCode);
        }
        String text = value.asText();
        return text == null ? "" : text;
    }

    private static String optionalScalarText(JsonNode node, String field) {
        JsonNode value = node.get(field);
        if (value == null || value.isNull() || !value.isValueNode()) {
            return null;
        }
        String text = value.asText();
        return text == null || text.isBlank() ? null : text.trim();
    }

    private static void requireIdentifier(String value, String code) {
        if (!IDENTIFIER.matcher(value).matches()) {
            throw new FuiouProtocolException(code);
        }
    }

    public record ParsedCallback(
            String paySsn,
            String payTm,
            String mchntCd,
            String keySign,
            String payState,
            String sourcePaySsn,
            boolean fySettle,
            String acntNoInfoList,
            String payAmt,
            String orderNo,
            String refundTm,
            String refundAmt,
            Instant occurredAt
    ) {
        public String sourceEventId() {
            return paySsn;
        }

        public String sourceInstanceId() {
            return mchntCd;
        }
    }
}
