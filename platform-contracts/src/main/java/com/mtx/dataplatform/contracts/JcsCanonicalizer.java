package com.mtx.dataplatform.contracts;

import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.erdtman.jcs.JsonCanonicalizer;

import java.io.IOException;
import java.math.BigInteger;
import java.util.Iterator;
import java.util.Map;

/**
 * Narrow adapter around the RFC 8785 implementation.
 * Jackson is used only for strict input checks; canonical bytes are produced by the JCS library.
 */
public final class JcsCanonicalizer {
    private static final BigInteger MAX_SAFE_INTEGER = BigInteger.valueOf(9_007_199_254_740_991L);
    private static final ObjectMapper STRICT_VALIDATOR = new ObjectMapper(
            JsonFactory.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION).build());

    private JcsCanonicalizer() {
    }

    public static String canonicalize(String json) {
        try {
            JsonNode parsed = STRICT_VALIDATOR.readTree(json);
            if (parsed == null || !parsed.isObject()) {
                throw new IllegalArgumentException("JCS contract input must be a JSON object");
            }
            validateNode(parsed);
            return new JsonCanonicalizer(json).getEncodedString();
        } catch (IOException exception) {
            throw new IllegalArgumentException("Contract JSON is not valid JCS input", exception);
        }
    }

    private static void validateNode(JsonNode node) {
        if (node.isTextual()) {
            requireWellFormedUnicode(node.textValue());
            return;
        }
        if (node.isNumber()) {
            if (!Double.isFinite(node.doubleValue())
                    || (node.isIntegralNumber()
                    && node.bigIntegerValue().abs().compareTo(MAX_SAFE_INTEGER) > 0)) {
                throw new IllegalArgumentException("Contract JSON number is outside the I-JSON safe range");
            }
            return;
        }
        if (node.isObject()) {
            Iterator<Map.Entry<String, JsonNode>> fields = node.fields();
            while (fields.hasNext()) {
                Map.Entry<String, JsonNode> field = fields.next();
                requireWellFormedUnicode(field.getKey());
                validateNode(field.getValue());
            }
            return;
        }
        if (node.isArray()) {
            node.forEach(JcsCanonicalizer::validateNode);
        }
    }

    private static void requireWellFormedUnicode(String value) {
        for (int index = 0; index < value.length(); index++) {
            char current = value.charAt(index);
            if (Character.isHighSurrogate(current)) {
                if (index + 1 >= value.length() || !Character.isLowSurrogate(value.charAt(index + 1))) {
                    throw new IllegalArgumentException("Contract JSON contains an unpaired Unicode surrogate");
                }
                index++;
            } else if (Character.isLowSurrogate(current)) {
                throw new IllegalArgumentException("Contract JSON contains an unpaired Unicode surrogate");
            }
        }
    }
}
