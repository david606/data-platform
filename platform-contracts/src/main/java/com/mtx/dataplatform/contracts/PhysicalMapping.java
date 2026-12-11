package com.mtx.dataplatform.contracts;

import java.util.Map;
import java.util.Objects;

/**
 * Contract-owned mapping from stable logical field IDs to physical column names.
 * Physical schema evidence is kept separate from the contract digest.
 */
public record PhysicalMapping(
        String physicalObjectName,
        String schemaDigest,
        Map<String, String> fieldColumns
) {
    public PhysicalMapping {
        requireText(physicalObjectName, "physicalObjectName");
        requireText(schemaDigest, "schemaDigest");
        if (!schemaDigest.matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException("schemaDigest must be a lowercase SHA-256 digest");
        }
        Objects.requireNonNull(fieldColumns, "fieldColumns");
        fieldColumns = Map.copyOf(fieldColumns);
        if (fieldColumns.isEmpty()) {
            throw new IllegalArgumentException("fieldColumns must not be empty");
        }
        fieldColumns.forEach((fieldId, column) -> {
            requireText(fieldId, "fieldId");
            requireText(column, "physical column");
        });
        if (fieldColumns.values().stream().distinct().count() != fieldColumns.size()) {
            throw new IllegalArgumentException("physical column mappings must be unique within an object");
        }
    }

    private static void requireText(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
    }
}
