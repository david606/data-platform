package com.mtx.dataplatform.ingestion.source.fuiou;

import com.fasterxml.jackson.core.JsonLocation;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 富友订单推送验签。
 *
 * <p><b>算法来源</b>：旧系统 {@code FuiouSignUtils}。规则是
 * {@code MD5(secret + 去掉 keySign 字段后的原文)}，UTF-8，小写十六进制，比较忽略大小写。
 * 删除 {@code keySign} 时只做原文切片，不重新序列化 JSON。</p>
 *
 * <p>不得复用美团或淘宝验签逻辑。</p>
 *
 * <p><b>证据边界</b>：正确性只由测试密钥 + PE-43 脱敏样本证明。真实富友平台验签为
 * {@code UNVERIFIED}。</p>
 */
public final class FuiouSignatureVerifier {

    public enum Outcome {
        VERIFIED,
        REJECTED,
        SIGNATURE_MISSING,
        NOT_CONFIGURED
    }

    private static final Pattern KEY_SIGN_PATTERN =
            Pattern.compile("\"keySign\"\\s*:\\s*\"([0-9a-fA-F]{32})\"");

    private final String secret;
    private final ObjectMapper mapper;

    public FuiouSignatureVerifier(String secret, ObjectMapper mapper) {
        this.secret = secret == null ? "" : secret.trim();
        this.mapper = mapper;
    }

    public boolean configured() {
        return !secret.isBlank();
    }

    public Outcome verify(String rawBody) {
        if (!configured()) {
            return Outcome.NOT_CONFIGURED;
        }
        if (rawBody == null || rawBody.isBlank()) {
            return Outcome.REJECTED;
        }
        final SignParts parts;
        try {
            parts = parseSign(rawBody);
        } catch (RuntimeException exception) {
            return Outcome.SIGNATURE_MISSING;
        }
        if (parts.keySign() == null || parts.keySign().isBlank()) {
            return Outcome.SIGNATURE_MISSING;
        }
        String expected = md5Hex(secret + parts.bodyWithoutSign());
        return expected.equalsIgnoreCase(parts.keySign()) ? Outcome.VERIFIED : Outcome.REJECTED;
    }

    public String sign(String bodyWithoutSign) {
        if (!configured() || bodyWithoutSign == null) {
            return null;
        }
        return md5Hex(secret + bodyWithoutSign);
    }

    public SignParts parseSign(String body) {
        Matcher matcher = KEY_SIGN_PATTERN.matcher(body);
        if (matcher.find()) {
            return new SignParts(matcher.group(1), removeKeySignField(body, matcher.start(), matcher.end()));
        }
        return parseSignFallback(body);
    }

    private SignParts parseSignFallback(String body) {
        try (JsonParser parser = mapper.getFactory().createParser(body)) {
            while (parser.nextToken() != null) {
                if (parser.currentToken() != JsonToken.FIELD_NAME
                        || !"keySign".equals(parser.currentName())) {
                    continue;
                }
                JsonLocation fieldStart = parser.currentTokenLocation();
                JsonToken valueToken = parser.nextToken();
                if (valueToken == null || !valueToken.isScalarValue()) {
                    throw new FuiouProtocolException("FUIOU_KEY_SIGN_INVALID");
                }
                String keySign = parser.getValueAsString();
                if (keySign == null || keySign.isBlank()) {
                    throw new FuiouProtocolException("FUIOU_KEY_SIGN_MISSING");
                }
                int start = toCharOffset(fieldStart, body);
                int end = toCharOffset(parser.currentLocation(), body);
                return new SignParts(keySign, removeKeySignField(body, start, end));
            }
            throw new FuiouProtocolException("FUIOU_KEY_SIGN_MISSING");
        } catch (FuiouProtocolException exception) {
            throw exception;
        } catch (IOException exception) {
            throw new FuiouProtocolException("FUIOU_PAYLOAD_INVALID_JSON", exception);
        }
    }

    private static int toCharOffset(JsonLocation location, String body) {
        long offset = location.getCharOffset();
        if (offset < 0 || offset > body.length()) {
            throw new FuiouProtocolException("FUIOU_KEY_SIGN_INVALID");
        }
        return (int) offset;
    }

    static String removeKeySignField(String body, int start, int end) {
        int removeStart = start;
        int removeEnd = end;
        int before = start - 1;
        while (before >= 0 && Character.isWhitespace(body.charAt(before))) {
            before--;
        }
        if (before >= 0 && body.charAt(before) == ',') {
            removeStart = before;
        } else {
            int after = end;
            while (after < body.length() && Character.isWhitespace(body.charAt(after))) {
                after++;
            }
            if (after < body.length() && body.charAt(after) == ',') {
                removeEnd = after + 1;
            }
        }
        return body.substring(0, removeStart) + body.substring(removeEnd);
    }

    private static String md5Hex(String content) {
        try {
            byte[] digest = MessageDigest.getInstance("MD5")
                    .digest(content.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("MD5 is unavailable", exception);
        }
    }

    public record SignParts(String keySign, String bodyWithoutSign) {
    }
}
