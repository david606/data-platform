package com.mtx.dataplatform.dataservice.queryexecution;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Creates detached, recursively immutable snapshots of query parameter values. */
final class QueryParameterValues {
    private QueryParameterValues() { }

    static Map<String, Object> immutableCopy(Map<String, Object> values) {
        if (values == null) throw new IllegalArgumentException("parameterValues must not be null");
        @SuppressWarnings("unchecked")
        Map<String, Object> copy = (Map<String, Object>) copyValue(values, new IdentityHashMap<>());
        return copy;
    }

    private static Object copyValue(Object value, IdentityHashMap<Object, Boolean> visiting) {
        if (value == null || value instanceof String || value instanceof Boolean
                || value instanceof Byte || value instanceof Short || value instanceof Integer
                || value instanceof Long || value instanceof BigInteger || value instanceof BigDecimal
                || value instanceof LocalDate || value instanceof LocalDateTime
                || value instanceof Instant || value instanceof OffsetDateTime) return value;
        if (value instanceof Float number) {
            if (!Float.isFinite(number)) throw new IllegalArgumentException("non-finite JSON number is not supported");
            return number;
        }
        if (value instanceof Double number) {
            if (!Double.isFinite(number)) throw new IllegalArgumentException("non-finite JSON number is not supported");
            return number;
        }
        if (visiting.put(value, Boolean.TRUE) != null) {
            throw new IllegalArgumentException("cyclic query parameter values are not supported");
        }
        try {
            if (value instanceof Map<?, ?> map) {
                Map<String, Object> copy = new LinkedHashMap<>();
                for (Map.Entry<?, ?> entry : map.entrySet()) {
                    if (!(entry.getKey() instanceof String key)) {
                        throw new IllegalArgumentException("JSON object keys must be non-null strings");
                    }
                    copy.put(key, copyValue(entry.getValue(), visiting));
                }
                return Collections.unmodifiableMap(copy);
            }
            if (value instanceof List<?> list) {
                List<Object> copy = new ArrayList<>(list.size());
                for (Object item : list) copy.add(copyValue(item, visiting));
                return Collections.unmodifiableList(copy);
            }
            throw new IllegalArgumentException("unsupported query parameter value type: " + value.getClass().getName());
        } finally {
            visiting.remove(value);
        }
    }
}
