package com.mtx.dataplatform.ingestion.source.fuiou;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.util.regex.Pattern;

/**
 * 解析富友订单推送 JSON。
 *
 * <p>必填字段来自旧系统 {@code FuiouOrderPayloadParser} / {@code FuiouOrderMessageVersionRules}
 * 与 PE-43：{@code orderNo}、{@code keySign}、{@code pushType}、{@code recUpdTm}、{@code mchntCd}、
 * {@code orderType}。另解析候选订单头所需原文：{@code shopId}、{@code orderState}、
 * {@code orderAmt}、{@code payAmt}、{@code crtTm}、{@code channelType}、{@code paySsn}。
 * {@code pushType} 只接受 {@code 1} 与 {@code 3}，其它值显式失败。</p>
 */
public final class FuiouOrderPushParser {

    public static final String SOURCE_ID = "fuiou-order-push";
    public static final String CALLBACK_PATH = "/order/store-push";
    public static final String PUSH_TYPE_PAYMENT_SUCCESS = "1";
    public static final String PUSH_TYPE_REFUND = "3";

    private static final Pattern IDENTIFIER = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._:-]{0,127}");
    private static final long MILLISECOND_TIMESTAMP_LOWER_BOUND = 10_000_000_000L;

    private final ObjectMapper mapper;

    public FuiouOrderPushParser(ObjectMapper mapper) {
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

        String orderNo = requiredScalarText(root, "orderNo", "FUIOU_ORDER_NO_MISSING");
        String orderType = requiredScalarText(root, "orderType", "FUIOU_ORDER_TYPE_MISSING");
        String pushType = requiredScalarText(root, "pushType", "FUIOU_PUSH_TYPE_MISSING");
        String recUpdTm = requiredScalarText(root, "recUpdTm", "FUIOU_REC_UPD_TM_MISSING");
        String mchntCd = requiredScalarText(root, "mchntCd", "FUIOU_MCHNT_CD_MISSING");
        String shopId = requiredScalarText(root, "shopId", "FUIOU_SHOP_ID_MISSING");
        String orderState = requiredScalarText(root, "orderState", "FUIOU_ORDER_STATE_MISSING");
        String orderAmt = requiredScalarText(root, "orderAmt", "FUIOU_ORDER_AMT_MISSING");
        String payAmt = requiredScalarText(root, "payAmt", "FUIOU_PAY_AMT_MISSING");
        String crtTm = requiredScalarText(root, "crtTm", "FUIOU_CRT_TM_MISSING");
        String channelType = requiredScalarText(root, "channelType", "FUIOU_CHANNEL_TYPE_MISSING");
        String paySsn = requiredScalarText(root, "paySsn", "FUIOU_PAY_SSN_MISSING");
        String keySign = requiredScalarText(root, "keySign", "FUIOU_KEY_SIGN_MISSING");

        if (!PUSH_TYPE_PAYMENT_SUCCESS.equals(pushType) && !PUSH_TYPE_REFUND.equals(pushType)) {
            throw new FuiouProtocolException("FUIOU_PUSH_TYPE_UNSUPPORTED:" + pushType);
        }
        requireIdentifier(orderNo, "FUIOU_ORDER_NO_INVALID");
        requireIdentifier(mchntCd, "FUIOU_MCHNT_CD_INVALID");
        requireIdentifier(keySign, "FUIOU_KEY_SIGN_INVALID");

        Instant occurredAt;
        try {
            occurredAt = parseRecUpdTm(recUpdTm);
        } catch (RuntimeException exception) {
            throw new FuiouProtocolException("FUIOU_REC_UPD_TM_INVALID", exception);
        }

        return new ParsedCallback(
                orderNo, orderType, pushType, recUpdTm, mchntCd,
                shopId, orderState, orderAmt, payAmt, crtTm, channelType, paySsn,
                keySign, occurredAt);
    }

    public String bestEffortOrderNo(byte[] rawBody) {
        try {
            JsonNode root = mapper.readTree(rawBody);
            return root == null ? null : optionalScalarText(root, "orderNo");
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

    static Instant parseRecUpdTm(String rawValue) {
        String trimmed = rawValue.trim();
        long raw = Long.parseLong(trimmed);
        if (raw < 0) {
            throw new IllegalArgumentException("FUIOU_REC_UPD_TM_NEGATIVE");
        }
        return raw < MILLISECOND_TIMESTAMP_LOWER_BOUND
                ? Instant.ofEpochSecond(raw)
                : Instant.ofEpochMilli(raw);
    }

    private static String requiredScalarText(JsonNode node, String field, String missingCode) {
        String value = optionalScalarText(node, field);
        if (value == null) {
            throw new FuiouProtocolException(missingCode);
        }
        return value;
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
            String orderNo,
            String orderType,
            String pushType,
            String recUpdTm,
            String mchntCd,
            String shopId,
            String orderState,
            String orderAmt,
            String payAmt,
            String crtTm,
            String channelType,
            String paySsn,
            String keySign,
            Instant occurredAt
    ) {
        public String sourceEventId() {
            return keySign;
        }

        public String sourceInstanceId() {
            return mchntCd;
        }
    }
}
