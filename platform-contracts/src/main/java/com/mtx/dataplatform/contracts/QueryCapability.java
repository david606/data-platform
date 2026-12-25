package com.mtx.dataplatform.contracts;

import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** 读取契约允许的、按字段显式声明的操作；未声明的操作视为拒绝。 */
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
