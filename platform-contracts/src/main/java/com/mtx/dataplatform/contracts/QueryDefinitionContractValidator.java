package com.mtx.dataplatform.contracts;

import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Verifies that a query definition stays within the field-level capabilities of its exact read contract.
 * This is a pure validation boundary; it does not resolve publications or access storage.
 */
public final class QueryDefinitionContractValidator {

    public void validate(QueryDefinition definition, DatasetReadContract contract) {
        Objects.requireNonNull(definition, "definition");
        Objects.requireNonNull(contract, "contract");

        if (!definition.contractIdentity().equals(contract.identity())) {
            throw new IllegalArgumentException("query definition is not bound to the supplied exact contract identity");
        }

        LogicalObjectDefinition logicalObject = contract.logicalObjects().stream()
                .filter(candidate -> candidate.logicalObjectId().equals(definition.logicalObjectId()))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("query definition references an unknown logical object"));

        Map<String, FieldDefinition> fields = logicalObject.fields().stream()
                .collect(Collectors.toMap(FieldDefinition::fieldId, Function.identity()));
        QueryCapability capability = contract.queryCapabilities().stream()
                .filter(candidate -> candidate.logicalObjectId().equals(definition.logicalObjectId()))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("contract has no query capability for logical object"));
        Map<String, QueryCapability.FieldCapability> fieldCapabilities = capability.fields();

        for (String fieldId : definition.outputFieldIds()) {
            requireKnownField(fields, fieldId);
            QueryCapability.FieldCapability fieldCapability = fieldCapabilities.get(fieldId);
            if (fieldCapability == null || !fieldCapability.projectable()) {
                throw new IllegalArgumentException("query definition projects a field that is not projectable: " + fieldId);
            }
        }

        Map<String, QueryDefinition.ParameterDefinition> parameters = definition.parameters().stream()
                .collect(Collectors.toMap(QueryDefinition.ParameterDefinition::parameterName, Function.identity()));
        for (QueryDefinition.FilterTemplate filter : definition.filterTemplates()) {
            FieldDefinition field = requireKnownField(fields, filter.fieldId());
            QueryCapability.FieldCapability fieldCapability = fieldCapabilities.get(filter.fieldId());
            if (fieldCapability == null || !fieldCapability.filterOperators().contains(filter.operator())) {
                throw new IllegalArgumentException("query definition uses a filter operation not allowed by contract: "
                        + filter.fieldId() + "/" + filter.operator());
            }
            if (filter.parameterName() != null) {
                QueryDefinition.ParameterDefinition parameter = parameters.get(filter.parameterName());
                if (parameter == null || parameter.logicalType() != field.logicalType()) {
                    throw new IllegalArgumentException("filter parameter type does not match logical field: "
                            + filter.fieldId());
                }
                if (filter.operator() == QueryCapability.FilterOperator.IN && parameter.maxItems() == null) {
                    throw new IllegalArgumentException("IN filter parameter must declare maxItems");
                }
            }
        }

        for (QueryDefinition.SortTemplate sort : definition.sortTemplates()) {
            requireKnownField(fields, sort.fieldId());
            QueryCapability.FieldCapability fieldCapability = fieldCapabilities.get(sort.fieldId());
            if (fieldCapability == null || !fieldCapability.sortable()) {
                throw new IllegalArgumentException("query definition sorts by a field that is not sortable: "
                        + sort.fieldId());
            }
        }
    }

    private static FieldDefinition requireKnownField(Map<String, FieldDefinition> fields, String fieldId) {
        FieldDefinition field = fields.get(fieldId);
        if (field == null) {
            throw new IllegalArgumentException("query definition references an unknown field: " + fieldId);
        }
        return field;
    }
}
