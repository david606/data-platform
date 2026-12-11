package com.mtx.dataplatform.contracts;

import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Immutable public definition of the logical read surface for one dataset version.
 * This model deliberately contains no persistence, framework, or query-engine types.
 */
public record DatasetReadContract(
        DatasetReadContractIdentity identity,
        Status status,
        String digestProfile,
        List<LogicalObjectDefinition> logicalObjects,
        List<QueryCapability> queryCapabilities,
        CompatibilityDeclaration compatibility
) {
    public DatasetReadContract {
        Objects.requireNonNull(identity, "identity");
        Objects.requireNonNull(status, "status");
        requireText(digestProfile, "digestProfile");
        Objects.requireNonNull(logicalObjects, "logicalObjects");
        logicalObjects = List.copyOf(logicalObjects);
        Objects.requireNonNull(queryCapabilities, "queryCapabilities");
        queryCapabilities = List.copyOf(queryCapabilities);
        Objects.requireNonNull(compatibility, "compatibility");

        if (logicalObjects.isEmpty()) {
            throw new IllegalArgumentException("contract must define at least one logical object");
        }
        Set<String> objectIds = new HashSet<>();
        for (LogicalObjectDefinition object : logicalObjects) {
            Objects.requireNonNull(object, "logicalObject");
            if (!objectIds.add(object.logicalObjectId())) {
                throw new IllegalArgumentException("duplicate logicalObjectId: " + object.logicalObjectId());
            }
        }
        Set<String> capabilityObjectIds = new HashSet<>();
        for (QueryCapability capability : queryCapabilities) {
            Objects.requireNonNull(capability, "queryCapability");
            if (!capabilityObjectIds.add(capability.logicalObjectId())) {
                throw new IllegalArgumentException("duplicate query capability for object: "
                        + capability.logicalObjectId());
            }
            if (!objectIds.contains(capability.logicalObjectId())) {
                throw new IllegalArgumentException("query capability references an unknown logical object");
            }
            Set<String> knownFieldIds = logicalObjects.stream()
                    .filter(object -> object.logicalObjectId().equals(capability.logicalObjectId()))
                    .findFirst().orElseThrow().fields().stream()
                    .map(FieldDefinition::fieldId).collect(java.util.stream.Collectors.toSet());
            if (!knownFieldIds.containsAll(capability.fields().keySet())) {
                throw new IllegalArgumentException("query capability references an unknown field");
            }
        }
        for (LogicalObjectDefinition object : logicalObjects) {
            if (!capabilityObjectIds.contains(object.logicalObjectId())) {
                throw new IllegalArgumentException("missing query capability for logical object: "
                        + object.logicalObjectId());
            }
        }
    }

    public enum Status {
        DRAFT, PUBLISHED, DEPRECATED, RETIRED
    }

    /** Explicit compatibility statement; V1 performs no implicit coercion or inference. */
    public record CompatibilityDeclaration(String policy, String statement) {
        public CompatibilityDeclaration {
            requireText(policy, "compatibility policy");
            requireText(statement, "compatibility statement");
        }
    }

    private static void requireText(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
    }
}
