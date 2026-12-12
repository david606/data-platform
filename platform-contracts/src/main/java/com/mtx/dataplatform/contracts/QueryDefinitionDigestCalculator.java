package com.mtx.dataplatform.contracts;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/**
 * Produces the immutable semantic identity of a Query Definition.
 *
 * <p>The canonical content includes the exact Dataset Read Contract identity and every
 * executable query-template constraint. Lifecycle and audit data are deliberately absent:
 * they describe registry state, not the query definition itself.</p>
 */
public final class QueryDefinitionDigestCalculator {
    public static final String PROFILE = "RFC8785_JCS_SHA256_V1";

    private final ObjectMapper objectMapper;

    public QueryDefinitionDigestCalculator() {
        this(new ObjectMapper());
    }

    QueryDefinitionDigestCalculator(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    /**
     * Returns the RFC 8785 canonical JSON persisted alongside the digest for auditability.
     */
    public String canonicalContent(QueryDefinition definition) {
        if (definition == null) {
            throw new IllegalArgumentException("definition must not be null");
        }
        try {
            String json = objectMapper.writeValueAsString(semanticContent(definition));
            return JcsCanonicalizer.canonicalize(json);
        } catch (Exception exception) {
            if (exception instanceof IllegalArgumentException illegalArgumentException) {
                throw illegalArgumentException;
            }
            throw new IllegalStateException("Unable to canonicalize Query Definition", exception);
        }
    }

    /**
     * Calculates lowercase hexadecimal SHA-256 over the UTF-8 RFC 8785 canonical content.
     */
    public String calculate(QueryDefinition definition) {
        byte[] canonicalBytes = canonicalContent(definition).getBytes(StandardCharsets.UTF_8);
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(canonicalBytes));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is not available in this Java runtime", exception);
        }
    }

    private ObjectNode semanticContent(QueryDefinition definition) {
        ObjectNode root = objectMapper.createObjectNode();
        root.put("digestProfile", PROFILE);
        root.put("datasetId", definition.contractIdentity().datasetId());
        root.put("queryId", definition.queryId());
        root.put("queryVersion", definition.queryVersion());

        ObjectNode contract = root.putObject("contractIdentity");
        contract.put("contractId", definition.contractIdentity().contractId());
        contract.put("contractVersion", definition.contractIdentity().contractVersion());
        contract.put("schemaVersion", definition.contractIdentity().schemaVersion());
        contract.put("contractDigest", definition.contractIdentity().contractDigest());

        root.put("logicalObjectId", definition.logicalObjectId());

        ArrayNode outputFields = root.putArray("outputFieldIds");
        definition.outputFieldIds().forEach(outputFields::add);

        ArrayNode parameters = root.putArray("parameters");
        definition.parameters().forEach(parameter -> {
            ObjectNode node = parameters.addObject();
            node.put("parameterName", parameter.parameterName());
            node.put("logicalType", parameter.logicalType().name());
            node.put("required", parameter.required());
            putNullableInteger(node, "maxLength", parameter.maxLength());
            putNullableInteger(node, "maxItems", parameter.maxItems());
        });

        ArrayNode filters = root.putArray("filterTemplates");
        definition.filterTemplates().forEach(filter -> {
            ObjectNode node = filters.addObject();
            node.put("templateId", filter.templateId());
            node.put("fieldId", filter.fieldId());
            node.put("operator", filter.operator().name());
            if (filter.parameterName() == null) node.putNull("parameterName");
            else node.put("parameterName", filter.parameterName());
        });

        ArrayNode sorts = root.putArray("sortTemplates");
        definition.sortTemplates().forEach(sort -> {
            ObjectNode node = sorts.addObject();
            node.put("templateId", sort.templateId());
            node.put("fieldId", sort.fieldId());
            node.put("direction", sort.direction().name());
        });

        ObjectNode page = root.putObject("pagePolicy");
        page.put("defaultPageSize", definition.pagePolicy().defaultPageSize());
        page.put("maxPageSize", definition.pagePolicy().maxPageSize());

        ObjectNode limits = root.putObject("executionLimits");
        limits.put("maxResultRows", definition.executionLimits().maxResultRows());
        limits.put("timeoutMillis", definition.executionLimits().timeoutMillis());
        limits.put("maxFilterCount", definition.executionLimits().maxFilterCount());
        limits.put("maxSortCount", definition.executionLimits().maxSortCount());
        return root;
    }

    private static void putNullableInteger(ObjectNode node, String name, Integer value) {
        if (value == null) node.putNull(name);
        else node.put(name, value);
    }
}
