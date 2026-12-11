package com.mtx.dataplatform.contracts;

import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/** Logical object exposed by a dataset, together with its exact physical mapping. */
public record LogicalObjectDefinition(
        String logicalObjectId,
        List<FieldDefinition> fields,
        PhysicalMapping physicalMapping
) {
    public LogicalObjectDefinition {
        requireText(logicalObjectId, "logicalObjectId");
        Objects.requireNonNull(fields, "fields");
        fields = List.copyOf(fields);
        Objects.requireNonNull(physicalMapping, "physicalMapping");
        if (fields.isEmpty()) {
            throw new IllegalArgumentException("logical object must define at least one field");
        }

        Set<String> fieldIds = new HashSet<>();
        Set<String> fieldNames = new HashSet<>();
        for (FieldDefinition field : fields) {
            Objects.requireNonNull(field, "field");
            if (!fieldIds.add(field.fieldId())) {
                throw new IllegalArgumentException("duplicate fieldId: " + field.fieldId());
            }
            if (!fieldNames.add(field.name())) {
                throw new IllegalArgumentException("duplicate field name: " + field.name());
            }
        }
        if (!physicalMapping.fieldColumns().keySet().equals(fieldIds)) {
            throw new IllegalArgumentException("physical mappings must cover every field exactly once");
        }
    }

    private static void requireText(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
    }
}
