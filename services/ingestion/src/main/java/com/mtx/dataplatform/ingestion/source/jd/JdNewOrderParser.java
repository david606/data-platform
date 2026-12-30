package com.mtx.dataplatform.ingestion.source.jd;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.format.ResolverStyle;
import java.util.regex.Pattern;

/**
 * 解析京东 newOrder 的 {@code jd_param_json}。
 *
 * <p>本切片只接受路径消息类型 {@code newOrder}。订单号取 {@code billId}（旧系统订单类对象字段），
 * 状态与时间取报文原始 {@code statusId}、{@code timestamp}，不映射平台订单状态，不发起查询。
 * {@code timestamp} 按旧系统合同为 {@code uuuu-MM-dd HH:mm:ss}（Asia/Shanghai）。</p>
 */
public final class JdNewOrderParser {

    public static final String SOURCE_ID = "jd-waimai-new-order";
    public static final String QUERY_SOURCE_ID = "jd-waimai-order-detail-query";
    public static final String MESSAGE_TYPE = "newOrder";
    public static final String CALLBACK_PATH = "/jd/djsw/newOrder";

    private static final Pattern IDENTIFIER = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._:-]{0,127}");
    private static final Pattern BUSINESS_TIMESTAMP =
            Pattern.compile("[0-9]{4}-[0-9]{2}-[0-9]{2} [0-9]{2}:[0-9]{2}:[0-9]{2}");
    private static final DateTimeFormatter BUSINESS_TIMESTAMP_FORMAT =
            DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss").withResolverStyle(ResolverStyle.STRICT);
    private static final ZoneId BUSINESS_ZONE = ZoneId.of("Asia/Shanghai");

    private final ObjectMapper mapper;

    public JdNewOrderParser(ObjectMapper mapper) {
        this.mapper = mapper;
    }

    public ParsedCallback parse(String messageType, String appKey, String sign, String paramJson,
            boolean encrypted) {
        if (messageType == null || !MESSAGE_TYPE.equals(messageType)) {
            throw new JdProtocolException("JD_MESSAGE_TYPE_UNSUPPORTED:"
                    + (messageType == null ? "" : messageType));
        }
        if (appKey == null || appKey.isBlank()) {
            throw new JdProtocolException("JD_APP_KEY_MISSING");
        }
        if (sign == null || sign.isBlank()) {
            throw new JdProtocolException("JD_SIGN_MISSING");
        }
        requireIdentifier(appKey.trim(), "JD_APP_KEY_INVALID");
        requireIdentifier(sign.trim(), "JD_SIGN_INVALID");
        if (paramJson == null || paramJson.isBlank()) {
            throw new JdProtocolException("JD_PARAM_JSON_MISSING");
        }

        final JsonNode root;
        try {
            root = mapper.readTree(paramJson);
        } catch (Exception exception) {
            throw new JdProtocolException("JD_PARAM_JSON_INVALID", exception);
        }
        if (root == null || !root.isObject()) {
            throw new JdProtocolException("JD_PARAM_JSON_OBJECT_REQUIRED");
        }

        String billId = requiredScalarText(root, "billId", "JD_BILL_ID_MISSING");
        String status = requiredScalarText(root, "statusId", "JD_STATUS_ID_MISSING");
        String timestamp = requiredScalarText(root, "timestamp", "JD_TIMESTAMP_MISSING");
        requireIdentifier(billId, "JD_BILL_ID_INVALID");

        Instant occurredAt;
        try {
            occurredAt = parseTimestamp(timestamp);
        } catch (RuntimeException exception) {
            throw new JdProtocolException("JD_TIMESTAMP_INVALID", exception);
        }
        return new ParsedCallback(MESSAGE_TYPE, appKey.trim(), sign.trim(), billId, status, timestamp,
                encrypted, occurredAt, paramJson);
    }

    public String bestEffortBillId(String paramJson) {
        try {
            JsonNode root = mapper.readTree(paramJson);
            return root == null ? null : optionalScalarText(root, "billId");
        } catch (Exception ignored) {
            return null;
        }
    }

    static Instant parseTimestamp(String rawValue) {
        String trimmed = rawValue.trim();
        if (!BUSINESS_TIMESTAMP.matcher(trimmed).matches()) {
            throw new IllegalArgumentException("JD_TIMESTAMP_FORMAT_INVALID");
        }
        try {
            return LocalDateTime.parse(trimmed, BUSINESS_TIMESTAMP_FORMAT)
                    .atZone(BUSINESS_ZONE)
                    .toInstant();
        } catch (DateTimeParseException exception) {
            throw new IllegalArgumentException("JD_TIMESTAMP_FORMAT_INVALID", exception);
        }
    }

    private static String requiredScalarText(JsonNode node, String field, String missingCode) {
        String value = optionalScalarText(node, field);
        if (value == null) {
            throw new JdProtocolException(missingCode);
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
            throw new JdProtocolException(code);
        }
    }

    public record ParsedCallback(
            String messageType,
            String appKey,
            String sign,
            String billId,
            String status,
            String timestamp,
            boolean encrypted,
            Instant occurredAt,
            String paramJson
    ) {
        public String sourceEventId() {
            return sign;
        }

        public String sourceInstanceId() {
            return appKey;
        }
    }
}
