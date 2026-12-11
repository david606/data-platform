package com.mtx.dataplatform.contracts;

import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** Explicit per-field operations allowed by the read contract; absence means denied. */
public record QueryCapability(
        String logicalObjectId,
        Map<String, FieldCapability> fields
) {
    public QueryCapability {
        requireText(logicalObjectId, "logicalObjectId");
        Objects.requireNonNull(fields, "fields");
        fields = Map.copyOf(fields);
        if (fields.isEmpty()) {
            throw new IllegalArgumentException("query capability fields must not be empty");
        }
        fields.forEach((fieldId, capability) -> {
            requireText(fieldId, "fieldId");
            Objects.requireNonNull(capability, "field capability");
        });
    }

    public record FieldCapability(
            boolean projectable,
            boolean sortable,
            Set<FilterOperator> filterOperators
    ) {
        public FieldCapability {
            Objects.requireNonNull(filterOperators, "filterOperators");
            filterOperators = Set.copyOf(filterOperators);
            if (!filterOperators.isEmpty() && filterOperators.contains(null)) {
                throw new IllegalArgumentException("filterOperators must not contain null");
            }
        }
    }

    public enum FilterOperator {
        EQUALS, NOT_EQUALS, IN, GREATER_THAN, GREATER_THAN_OR_EQUAL,
        LESS_THAN, LESS_THAN_OR_EQUAL, IS_NULL, IS_NOT_NULL, PREFIX
    }

    private static void requireText(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
    }
}
