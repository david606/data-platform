package com.mtx.dataplatform.contracts;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Comparator;
import java.util.HexFormat;

/**
 * Computes the semantic SHA-256 identity of a Dataset Read Contract using RFC 8785 JCS.
 * Lifecycle status and the digest field itself are excluded; the declared digest profile is included.
 */
public final class DatasetReadContractDigestCalculator {
    public static final String PROFILE = "RFC8785_JCS_SHA256_V1";

    private final ObjectMapper objectMapper;

    public DatasetReadContractDigestCalculator() {
        this(new ObjectMapper());
    }

    DatasetReadContractDigestCalculator(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    public String calculate(DatasetReadContract contract) {
        if (contract == null) {
            throw new IllegalArgumentException("contract must not be null");
        }
        if (!PROFILE.equals(contract.digestProfile())) {
            throw new IllegalArgumentException("Unsupported contract digest profile: " + contract.digestProfile());
        }

        try {
            String semanticJson = objectMapper.writeValueAsString(semanticContent(contract));
            byte[] canonicalBytes = JcsCanonicalizer.canonicalize(semanticJson).getBytes(StandardCharsets.UTF_8);
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(canonicalBytes));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is not available in this Java runtime", exception);
        } catch (Exception exception) {
            if (exception instanceof IllegalArgumentException illegalArgumentException) {
                throw illegalArgumentException;
            }
            throw new IllegalStateException("Unable to calculate Dataset Read Contract digest", exception);
        }
    }

    private ObjectNode semanticContent(DatasetReadContract contract) {
        var identity = contract.identity();
        ObjectNode root = objectMapper.createObjectNode();
        root.put("datasetId", identity.datasetId());
        root.put("contractId", identity.contractId());
        root.put("contractVersion", identity.contractVersion());
        root.put("schemaVersion", identity.schemaVersion());
        root.put("digestProfile", contract.digestProfile());

        ArrayNode logicalObjects = root.putArray("logicalObjects");
        for (LogicalObjectDefinition logicalObject : contract.logicalObjects()) {
            ObjectNode objectNode = logicalObjects.addObject();
            objectNode.put("logicalObjectId", logicalObject.logicalObjectId());
            ArrayNode fields = objectNode.putArray("fields");
            for (FieldDefinition field : logicalObject.fields()) {
                ObjectNode fieldNode = fields.addObject();
                fieldNode.put("fieldId", field.fieldId());
                fieldNode.put("name", field.name());
                fieldNode.put("logicalType", field.logicalType().name());
                fieldNode.put("nullable", field.nullable());
                if (field.precision() == null) fieldNode.putNull("precision");
                else fieldNode.put("precision", field.precision());
                if (field.scale() == null) fieldNode.putNull("scale");
                else fieldNode.put("scale", field.scale());
            }

            PhysicalMapping mapping = logicalObject.physicalMapping();
            ObjectNode physical = objectNode.putObject("physicalMapping");
            physical.put("physicalObjectName", mapping.physicalObjectName());
            physical.put("schemaDigest", mapping.schemaDigest());
            ObjectNode columns = physical.putObject("fieldColumns");
            mapping.fieldColumns().forEach(columns::put);
        }

        ArrayNode capabilities = root.putArray("queryCapabilities");
        contract.queryCapabilities().stream()
                .sorted(Comparator.comparing(QueryCapability::logicalObjectId))
                .forEach(capability -> {
                    ObjectNode capabilityNode = capabilities.addObject();
                    capabilityNode.put("logicalObjectId", capability.logicalObjectId());
                    ObjectNode fields = capabilityNode.putObject("fields");
                    capability.fields().forEach((fieldId, fieldCapability) -> {
                        ObjectNode fieldNode = fields.putObject(fieldId);
                        fieldNode.put("projectable", fieldCapability.projectable());
                        fieldNode.put("sortable", fieldCapability.sortable());
                        ArrayNode operators = fieldNode.putArray("filterOperators");
                        fieldCapability.filterOperators().stream()
                                .map(Enum::name).sorted().forEach(operators::add);
                    });
                });

        ObjectNode compatibility = root.putObject("compatibility");
        compatibility.put("policy", contract.compatibility().policy());
        compatibility.put("statement", contract.compatibility().statement());
        return root;
    }
}
