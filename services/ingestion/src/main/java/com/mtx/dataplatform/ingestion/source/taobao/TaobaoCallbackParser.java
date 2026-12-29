package com.mtx.dataplatform.ingestion.source.taobao;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 解析淘宝闪购 JSON 回调，并完成 {@code message} 二次解析。
 *
 * <p>外层必填字段来自旧系统 {@code TaobaoCallbackAdapter}：
 * {@code type}、{@code message}、{@code signature}、{@code appId}、{@code timestamp}、
 * {@code requestId}。{@code message} 必须是 JSON 字符串，再解析为对象。
 * 类型 217 的订单号取 {@code message.id}；退款通知 23/25/33/35/37/39 的订单号取
 * {@code message.orderId}。</p>
 */
public final class TaobaoCallbackParser {

    public static final int TYPE_217 = 217;
    public static final int TYPE_23 = 23;
    public static final int TYPE_25 = 25;
    public static final int TYPE_33 = 33;
    public static final int TYPE_35 = 35;
    public static final int TYPE_37 = 37;
    public static final int TYPE_39 = 39;
    private static final Set<Integer> REFUND_NOTIFY_TYPES = Set.of(
            TYPE_23, TYPE_25, TYPE_33, TYPE_35, TYPE_37, TYPE_39);
    public static final String SOURCE_ID = "taobao-shangou-order";
    public static final String QUERY_SOURCE_ID = "taobao-shangou-order-detail-query";
    public static final String REFUND_QUERY_SOURCE_ID = "taobao-shangou-refund-food-query";
    public static final String CALLBACK_PATH = "/internal/ingestion/taobao/callbacks/order-effective";

    private static final Pattern IDENTIFIER = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._:-]{0,127}");
    private static final Pattern EPOCH_TEXT = Pattern.compile("[0-9]{1,13}");
    private static final long MILLISECOND_TIMESTAMP_LOWER_BOUND = 10_000_000_000L;

    private final ObjectMapper mapper;

    public TaobaoCallbackParser(ObjectMapper mapper) {
        this.mapper = mapper;
    }

    public ParsedCallback parse(byte[] rawBody) {
        if (rawBody == null || rawBody.length == 0) {
            throw new TaobaoProtocolException("TAOBAO_PAYLOAD_EMPTY");
        }
        final JsonNode root;
        try {
            root = mapper.readTree(rawBody);
        } catch (Exception exception) {
            throw new TaobaoProtocolException("TAOBAO_PAYLOAD_INVALID_JSON", exception);
        }
        if (root == null || !root.isObject()) {
            throw new TaobaoProtocolException("TAOBAO_PAYLOAD_OBJECT_REQUIRED");
        }

        String signature = textValue(root, "signature");
        String typeText = requiredText(root, "type", "TAOBAO_FIELD_MISSING:type");
        int type;
        try {
            type = Integer.parseInt(typeText);
        } catch (NumberFormatException exception) {
            throw new TaobaoProtocolException("TAOBAO_FIELD_TYPE_MISMATCH:type", exception);
        }
        if (type != TYPE_217 && !isRefundNotifyType(type)) {
            throw new TaobaoProtocolException("TAOBAO_CALLBACK_TYPE_UNSUPPORTED:" + type);
        }

        String messageJson = requiredText(root, "message", "TAOBAO_FIELD_MISSING:message");
        JsonNode message = parseMessage(messageJson);
        String orderId = type == TYPE_217
                ? requiredText(message, "id", "TAOBAO_ORDER_ID_MISSING")
                : requiredText(message, "orderId", "TAOBAO_ORDER_ID_MISSING");
        String appId = requiredText(root, "appId", "TAOBAO_FIELD_MISSING:appId");
        String timestamp = requiredText(root, "timestamp", "TAOBAO_FIELD_MISSING:timestamp");
        String requestId = requiredText(root, "requestId", "TAOBAO_FIELD_MISSING:requestId");
        String shopId = optionalText(message, "shopId");

        requireIdentifier(orderId, "TAOBAO_ORDER_ID_INVALID");
        requireIdentifier(appId, "TAOBAO_APP_ID_INVALID");
        requireIdentifier(requestId, "TAOBAO_REQUEST_ID_INVALID");
        if (shopId != null) {
            requireIdentifier(shopId, "TAOBAO_SHOP_ID_INVALID");
        }

        Instant occurredAt;
        try {
            occurredAt = parseTimestamp(timestamp);
        } catch (RuntimeException exception) {
            throw new TaobaoProtocolException("TAOBAO_FIELD_TYPE_MISMATCH:timestamp", exception);
        }

        return new ParsedCallback(
                type, orderId, appId, shopId, requestId, timestamp, occurredAt,
                signature, messageJson, message);
    }

    public String bestEffortOrderId(byte[] rawBody) {
        try {
            JsonNode root = mapper.readTree(rawBody);
            if (root == null || !root.isObject() || !root.path("message").isTextual()) {
                return null;
            }
            JsonNode message = mapper.readTree(root.get("message").asText());
            if (message == null || !message.isObject()) {
                return null;
            }
            String orderId = optionalText(message, "id");
            return orderId != null ? orderId : optionalText(message, "orderId");
        } catch (Exception ignored) {
            return null;
        }
    }

    public String bestEffortType(byte[] rawBody) {
        try {
            JsonNode root = mapper.readTree(rawBody);
            return root == null ? null : optionalText(root, "type");
        } catch (Exception ignored) {
            return null;
        }
    }

    public String bestEffortAppId(byte[] rawBody) {
        try {
            JsonNode root = mapper.readTree(rawBody);
            return root == null ? null : optionalText(root, "appId");
        } catch (Exception ignored) {
            return null;
        }
    }

    public String signatureOf(byte[] rawBody) {
        try {
            JsonNode root = mapper.readTree(rawBody);
            return root == null ? null : textValue(root, "signature");
        } catch (Exception ignored) {
            return null;
        }
    }

    private JsonNode parseMessage(String messageJson) {
        try {
            JsonNode message = mapper.readTree(messageJson);
            if (message == null || !message.isObject()) {
                throw new TaobaoProtocolException("TAOBAO_MESSAGE_OBJECT_REQUIRED");
            }
            return message;
        } catch (JsonProcessingException exception) {
            throw new TaobaoProtocolException("TAOBAO_MESSAGE_INVALID_JSON", exception);
        }
    }

    private static String requiredText(JsonNode node, String field, String missingCode) {
        String value = optionalText(node, field);
        if (value == null) {
            throw new TaobaoProtocolException(missingCode);
        }
        return value;
    }

    private static String optionalText(JsonNode node, String field) {
        JsonNode value = node.get(field);
        if (value == null || value.isNull() || !value.isValueNode()) {
            return null;
        }
        String text = value.asText();
        return text == null || text.isBlank() ? null : text.trim();
    }

    private static String textValue(JsonNode node, String field) {
        JsonNode value = node.get(field);
        if (value == null || value.isNull() || !value.isValueNode()) {
            return null;
        }
        String text = value.asText();
        return text == null || text.isBlank() ? null : text.trim();
    }

    private static void requireIdentifier(String value, String code) {
        if (!IDENTIFIER.matcher(value).matches()) {
            throw new TaobaoProtocolException(code);
        }
    }

    /**
     * 旧系统把小于 {@code 10_000_000_000} 的时间戳按秒处理，否则按毫秒处理。
     */
    static Instant parseTimestamp(String rawValue) {
        String trimmed = rawValue.trim();
        if (EPOCH_TEXT.matcher(trimmed).matches()) {
            long raw = Long.parseLong(trimmed);
            return raw < MILLISECOND_TIMESTAMP_LOWER_BOUND
                    ? Instant.ofEpochSecond(raw)
                    : Instant.ofEpochMilli(raw);
        }
        try {
            return Instant.parse(trimmed);
        } catch (DateTimeParseException exception) {
            throw new IllegalArgumentException("TAOBAO_TIMESTAMP_INVALID", exception);
        }
    }

    public static boolean isRefundNotifyType(int type) {
        return REFUND_NOTIFY_TYPES.contains(type);
    }

    public static boolean isRefundNotifyType(String typeText) {
        if (typeText == null || typeText.isBlank()) {
            return false;
        }
        try {
            return isRefundNotifyType(Integer.parseInt(typeText.trim()));
        } catch (NumberFormatException ignored) {
            return false;
        }
    }

    public record ParsedCallback(
            int type,
            String orderId,
            String appId,
            String shopId,
            String requestId,
            String timestamp,
            Instant occurredAt,
            String signature,
            String messageJson,
            JsonNode message
    ) {
        public String sourceEventId() {
            return orderId + ":" + type + ":" + timestamp;
        }

        public boolean refundNotify() {
            return isRefundNotifyType(type);
        }

        public String sourceInstanceId() {
            return appId;
        }
    }
}
