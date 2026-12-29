package com.mtx.dataplatform.ingestion.source.jd;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 京东回调 form 解析。
 *
 * <p>京东报文是 {@code application/x-www-form-urlencoded}。本类只做一次标准 form 解码
 * （{@code +} 表示空格），不套用美团的二次百分号解码白名单。验签使用解码后的字段值。</p>
 */
public final class JdFormDecoder {

    public static final String SIGN_PARAMETER = "sign";
    public static final String APP_KEY_PARAMETER = "app_key";
    public static final String PARAM_JSON = "jd_param_json";
    public static final String ENCRYPT_PARAM_JSON = "encrypt_jd_param_json";

    private JdFormDecoder() {
    }

    public static DecodedForm decode(byte[] body) {
        String text = decodeUtf8(body);
        List<Map.Entry<String, String>> rawPairs = parseRawPairs(text);
        Map<String, String> decoded = new LinkedHashMap<>();
        for (Map.Entry<String, String> pair : rawPairs) {
            decoded.put(pair.getKey(), percentDecode(pair.getValue(), true));
        }
        return new DecodedForm(List.copyOf(rawPairs), Collections.unmodifiableMap(decoded));
    }

    private static List<Map.Entry<String, String>> parseRawPairs(String body) {
        List<Map.Entry<String, String>> pairs = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        int start = 0;
        while (start <= body.length()) {
            int end = body.indexOf('&', start);
            if (end < 0) {
                end = body.length();
            }
            if (end > start) {
                String segment = body.substring(start, end);
                int equals = segment.indexOf('=');
                if (equals < 0) {
                    throw new JdProtocolException("JD_FORM_SEGMENT_INVALID");
                }
                String name = percentDecode(segment.substring(0, equals), true);
                if (name.isEmpty()) {
                    throw new JdProtocolException("JD_FORM_PARAMETER_NAME_EMPTY");
                }
                if (!seen.add(name)) {
                    throw new JdProtocolException("JD_FORM_DUPLICATE_PARAMETER");
                }
                pairs.add(Map.entry(name, segment.substring(equals + 1)));
            }
            start = end + 1;
        }
        if (pairs.isEmpty()) {
            throw new JdProtocolException("JD_FORM_EMPTY");
        }
        return pairs;
    }

    private static String decodeUtf8(byte[] body) {
        if (body == null || body.length == 0) {
            throw new JdProtocolException("JD_FORM_EMPTY");
        }
        CharsetDecoder decoder = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT);
        try {
            return decoder.decode(ByteBuffer.wrap(body)).toString();
        } catch (CharacterCodingException exception) {
            throw new JdProtocolException("JD_FORM_ENCODING_INVALID", exception);
        }
    }

    static String percentDecode(String value, boolean plusAsSpace) {
        if (value == null || value.isEmpty()) {
            return value == null ? "" : value;
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream(value.length());
        int index = 0;
        while (index < value.length()) {
            char current = value.charAt(index);
            if (current == '%') {
                if (index + 2 >= value.length()) {
                    throw new JdProtocolException("JD_FORM_ESCAPE_INVALID");
                }
                int high = Character.digit(value.charAt(index + 1), 16);
                int low = Character.digit(value.charAt(index + 2), 16);
                if (high < 0 || low < 0) {
                    throw new JdProtocolException("JD_FORM_ESCAPE_INVALID");
                }
                out.write((high << 4) | low);
                index += 3;
                continue;
            }
            if (current == '+' && plusAsSpace) {
                out.write(' ');
                index++;
                continue;
            }
            int codePoint = value.codePointAt(index);
            byte[] encoded = new String(Character.toChars(codePoint)).getBytes(StandardCharsets.UTF_8);
            out.write(encoded, 0, encoded.length);
            index += Character.charCount(codePoint);
        }
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }

    public record DecodedForm(List<Map.Entry<String, String>> rawParams, Map<String, String> values) {

        public String text(String name) {
            return values.get(name);
        }

        public boolean contains(String name) {
            return values.containsKey(name);
        }
    }
}
