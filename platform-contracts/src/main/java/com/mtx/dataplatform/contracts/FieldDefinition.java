package com.mtx.dataplatform.contracts;

import java.util.Objects;

/** Stable logical field identity and its declared logical type. */
public record FieldDefinition(
        String fieldId,
        String name,
        LogicalType logicalType,
        boolean nullable,
        Integer precision,
        Integer scale
) {
    public FieldDefinition {
        requireText(fieldId, "fieldId");
        requireText(name, "name");
        Objects.requireNonNull(logicalType, "logicalType");
        if (precision != null && precision < 1) {
            throw new IllegalArgumentException("precision must be positive");
        }
        if (scale != null && scale < 0) {
            throw new IllegalArgumentException("scale must not be negative");
        }
        if (scale != null && precision == null) {
            throw new IllegalArgumentException("scale requires precision");
        }
        if (scale != null && scale > precision) {
            throw new IllegalArgumentException("scale must not exceed precision");
        }
        if (logicalType != LogicalType.DECIMAL && (precision != null || scale != null)) {
            throw new IllegalArgumentException("precision and scale are only valid for DECIMAL fields");
        }
    }

    public enum LogicalType {
        STRING, INTEGER, LONG, DECIMAL, BOOLEAN, DATE, TIMESTAMP, JSON
    }

    private static void requireText(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
    }
}
