package com.mtx.dataplatform.common;

import java.util.UUID;
import java.util.regex.Pattern;

/** Validated request correlation identifier shared by technical adapters. */
public record CorrelationId(String value) {\n    public static final String HEADER_NAME = "X-Correlation-Id";\n    public static final String MDC_KEY = "correlationId";
    private static final Pattern SAFE_VALUE = Pattern.compile("[A-Za-z0-9._:-]{1,128}");

    public CorrelationId {
        if (value == null || !SAFE_VALUE.matcher(value).matches()) {
            throw new IllegalArgumentException("Invalid correlation id");
        }
    }

    public static CorrelationId create() {
        return new CorrelationId(UUID.randomUUID().toString());
    }

    public static CorrelationId fromUntrusted(String candidate) {
        return candidate != null && SAFE_VALUE.matcher(candidate).matches()
                ? new CorrelationId(candidate)
                : create();
    }
}
