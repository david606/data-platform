package com.mtx.dataplatform.dataservice.queryregistry;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mtx.dataplatform.contracts.DatasetReadContractIdentity;
import com.mtx.dataplatform.contracts.FieldDefinition;
import com.mtx.dataplatform.contracts.QueryCapability;
import com.mtx.dataplatform.contracts.QueryDefinition;
import com.mtx.dataplatform.contracts.QueryDefinitionDigestCalculator;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Rehydrates the executable definition from the registry's canonical semantic document.
 *
 * <p>The registry row is the authority for the dataset identity and digest. Re-serialization
 * through the canonical digest calculator detects malformed or altered persisted content before
 * a definition can cross into query planning.</p>
 */
@Component
public final class QueryDefinitionCodec {

    private final ObjectMapper objectMapper;
    private final QueryDefinitionDigestCalculator digestCalculator;

    public QueryDefinitionCodec() {
        this(new ObjectMapper(), new QueryDefinitionDigestCalculator());
    }

    QueryDefinitionCodec(ObjectMapper objectMapper, QueryDefinitionDigestCalculator digestCalculator) {
        this.objectMapper = Objects.requireNonNull(objectMapper, "objectMapper");
        this.digestCalculator = Objects.requireNonNull(digestCalculator, "digestCalculator");
    }

    public QueryDefinition decode(QueryDefinitionRegistryRepository.StoredQueryDefinition stored) {
        Objects.requireNonNull(stored, "stored");
        if (!QueryDefinitionDigestCalculator.PROFILE.equals(stored.digestProfile())) {
            throw invalid("Unsupported Query Definition digest profile: " + stored.digestProfile());
        }

        try {
            JsonNode root = objectMapper.readTree(stored.canonicalContent());
            if (!QueryDefinitionDigestCalculator.PROFILE.equals(text(root, "digestProfile"))) {
                throw invalid("Canonical Query Definition content has an unexpected digest profile");
            }
            JsonNode contract = required(root, "contractIdentity");
            DatasetReadContractIdentity identity = new DatasetReadContractIdentity(
                    text(root, "datasetId"),
                    text(contract, "contractId"),
                    text(contract, "contractVersion"),
                    text(contract, "schemaVersion"),
                    text(contract, "contractDigest")
            );
            if (!stored.datasetId().equals(identity.datasetId())
                    || !stored.queryId().equals(text(root, "queryId"))
                    || !stored.queryVersion().equals(text(root, "queryVersion"))
                    || !stored.contractId().equals(identity.contractId())
                    || !stored.contractVersion().equals(identity.contractVersion())
                    || !stored.schemaVersion().equals(identity.schemaVersion())
                    || !stored.contractDigest().equals(identity.contractDigest())) {
                throw invalid("Canonical Query Definition identity does not match its registry row");
            }

            List<String> outputFields = strings(root, "outputFieldIds");
            List<QueryDefinition.ParameterDefinition> parameters = new ArrayList<>();
            for (JsonNode node : array(root, "parameters")) {
                JsonNode required = required(node, "required");
                if (!required.isBoolean()) throw invalid("Parameter required flag must be boolean");
                parameters.add(new QueryDefinition.ParameterDefinition(
                        text(node, "parameterName"),
                        FieldDefinition.LogicalType.valueOf(text(node, "logicalType")),
                        required.asBoolean(),
                        nullableInteger(node, "maxLength"),
                        nullableInteger(node, "maxItems")
                ));
            }

            List<QueryDefinition.FilterTemplate> filters = new ArrayList<>();
            for (JsonNode node : array(root, "filterTemplates")) {
                JsonNode parameter = required(node, "parameterName");
                if (!parameter.isNull() && !parameter.isTextual()) {
                    throw invalid("Filter parameterName must be text or null");
                }
                filters.add(new QueryDefinition.FilterTemplate(
                        text(node, "templateId"),
                        text(node, "fieldId"),
                        QueryCapability.FilterOperator.valueOf(text(node, "operator")),
                        parameter.isNull() ? null : parameter.asText()
                ));
            }

            List<QueryDefinition.SortTemplate> sorts = new ArrayList<>();
            for (JsonNode node : array(root, "sortTemplates")) {
                sorts.add(new QueryDefinition.SortTemplate(
                        text(node, "templateId"),
                        text(node, "fieldId"),
                        QueryDefinition.SortDirection.valueOf(text(node, "direction"))
                ));
            }

            JsonNode page = required(root, "pagePolicy");
            JsonNode limits = required(root, "executionLimits");
            QueryDefinition definition = new QueryDefinition(
                    text(root, "queryId"),
                    text(root, "queryVersion"),
                    identity,
                    text(root, "logicalObjectId"),
                    outputFields,
                    parameters,
                    filters,
                    sorts,
                    new QueryDefinition.PagePolicy(
                            integer(page, "defaultPageSize"), integer(page, "maxPageSize")),
                    new QueryDefinition.ExecutionLimits(
                            integer(limits, "maxResultRows"),
                            integer(limits, "timeoutMillis"),
                            integer(limits, "maxFilterCount"),
                            integer(limits, "maxSortCount"))
            );

            String canonical = digestCalculator.canonicalContent(definition);
            String digest = digestCalculator.calculate(definition);
            if (!canonical.equals(stored.canonicalContent()) || !digest.equals(stored.queryDigest())) {
                throw invalid("Stored Query Definition content does not match its immutable digest");
            }
            return definition;
        } catch (QueryDefinitionDecodeException exception) {
            throw exception;
        } catch (Exception exception) {
            throw new QueryDefinitionDecodeException("Unable to decode stored Query Definition", exception);
        }
    }

    private static JsonNode required(JsonNode parent, String field) {
        JsonNode value = parent == null ? null : parent.get(field);
        if (value == null || value.isMissingNode()) {
            throw invalid("Canonical Query Definition is missing field: " + field);
        }
        return value;
    }

    private static String text(JsonNode parent, String field) {
        JsonNode value = required(parent, field);
        if (!value.isTextual() || value.asText().isBlank()) {
            throw invalid("Canonical Query Definition field must be non-blank text: " + field);
        }
        return value.asText();
    }

    private static int integer(JsonNode parent, String field) {
        JsonNode value = required(parent, field);
        if (!value.isIntegralNumber() || !value.canConvertToInt()) {
            throw invalid("Canonical Query Definition field must be an integer: " + field);
        }
        return value.intValue();
    }

    private static Integer nullableInteger(JsonNode parent, String field) {
        JsonNode value = required(parent, field);
        if (value.isNull()) return null;
        if (!value.isIntegralNumber() || !value.canConvertToInt()) {
            throw invalid("Canonical Query Definition field must be an integer: " + field);
        }
        return value.intValue();
    }

    private static List<String> strings(JsonNode parent, String field) {
        List<String> values = new ArrayList<>();
        for (JsonNode node : array(parent, field)) {
            if (!node.isTextual()) throw invalid("Canonical Query Definition array must contain text: " + field);
            values.add(node.asText());
        }
        return List.copyOf(values);
    }

    private static List<JsonNode> array(JsonNode parent, String field) {
        JsonNode value = required(parent, field);
        if (!value.isArray()) throw invalid("Canonical Query Definition field must be an array: " + field);
        List<JsonNode> values = new ArrayList<>();
        value.forEach(values::add);
        return values;
    }

    private static QueryDefinitionDecodeException invalid(String message) {
        return new QueryDefinitionDecodeException(message);
    }

    public static class QueryDefinitionDecodeException extends IllegalStateException {
        public QueryDefinitionDecodeException(String message) { super(message); }
        public QueryDefinitionDecodeException(String message, Throwable cause) { super(message, cause); }
    }
}
