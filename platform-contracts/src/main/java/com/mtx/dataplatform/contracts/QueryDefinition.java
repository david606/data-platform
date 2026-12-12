package com.mtx.dataplatform.contracts;

import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Immutable, versioned query template bound to one exact Dataset Read Contract.
 *
 * <p>The definition contains logical field IDs and named parameters only. It never accepts
 * physical table or column names, SQL fragments, or caller-provided expressions. Physical
 * resolution is deferred to the Data Service planner after exact publication resolution.</p>
 */
public record QueryDefinition(
        String queryId,
        String queryVersion,
        DatasetReadContractIdentity contractIdentity,
        String logicalObjectId,
        List<String> outputFieldIds,
        List<ParameterDefinition> parameters,
        List<FilterTemplate> filterTemplates,
        List<SortTemplate> sortTemplates,
        PagePolicy pagePolicy,
        ExecutionLimits executionLimits
) {
    public QueryDefinition {
        requireText(queryId, "queryId");
        requireText(queryVersion, "queryVersion");
        Objects.requireNonNull(contractIdentity, "contractIdentity");
        requireText(logicalObjectId, "logicalObjectId");
        Objects.requireNonNull(outputFieldIds, "outputFieldIds");
        outputFieldIds = List.copyOf(outputFieldIds);
        Objects.requireNonNull(parameters, "parameters");
        parameters = List.copyOf(parameters);
        Objects.requireNonNull(filterTemplates, "filterTemplates");
        filterTemplates = List.copyOf(filterTemplates);
        Objects.requireNonNull(sortTemplates, "sortTemplates");
        sortTemplates = List.copyOf(sortTemplates);
        Objects.requireNonNull(pagePolicy, "pagePolicy");
        Objects.requireNonNull(executionLimits, "executionLimits");

        if (outputFieldIds.isEmpty()) {
            throw new IllegalArgumentException("query definition must project at least one field");
        }
        requireUnique(outputFieldIds, "output field");
        requireUnique(parameters.stream().map(ParameterDefinition::parameterName).toList(), "parameter");
        requireUnique(filterTemplates.stream().map(FilterTemplate::templateId).toList(), "filter template");
        requireUnique(sortTemplates.stream().map(SortTemplate::templateId).toList(), "sort template");

        Set<String> parameterNames = new HashSet<>();
        parameters.forEach(parameter -> parameterNames.add(parameter.parameterName()));
        for (FilterTemplate filter : filterTemplates) {
            if (filter.parameterName() != null && !parameterNames.contains(filter.parameterName())) {
                throw new IllegalArgumentException("filter template references an unknown parameter: "
                        + filter.parameterName());
            }
        }
        if (filterTemplates.size() > executionLimits.maxFilterCount()) {
            throw new IllegalArgumentException("filter template count exceeds execution limit");
        }
        if (sortTemplates.size() > executionLimits.maxSortCount()) {
            throw new IllegalArgumentException("sort template count exceeds execution limit");
        }
    }

    public record ParameterDefinition(
            String parameterName,
            FieldDefinition.LogicalType logicalType,
            boolean required,
            Integer maxLength,
            Integer maxItems
    ) {
        public ParameterDefinition {
            requireText(parameterName, "parameterName");
            Objects.requireNonNull(logicalType, "logicalType");
            if (maxLength != null && maxLength < 1) {
                throw new IllegalArgumentException("parameter maxLength must be positive");
            }
            if (maxItems != null && maxItems < 1) {
                throw new IllegalArgumentException("parameter maxItems must be positive");
            }
            if (logicalType != FieldDefinition.LogicalType.STRING && maxLength != null) {
                throw new IllegalArgumentException("maxLength is only valid for STRING parameters");
            }
        }
    }

    /** A filter is selected by template ID; its field and operator are never caller supplied. */
    public record FilterTemplate(
            String templateId,
            String fieldId,
            QueryCapability.FilterOperator operator,
            String parameterName
    ) {
        public FilterTemplate {
            requireText(templateId, "templateId");
            requireText(fieldId, "fieldId");
            Objects.requireNonNull(operator, "operator");
            boolean unary = operator == QueryCapability.FilterOperator.IS_NULL
                    || operator == QueryCapability.FilterOperator.IS_NOT_NULL;
            if (unary && parameterName != null) {
                throw new IllegalArgumentException("null-check filter templates must not reference a parameter");
            }
            if (!unary && (parameterName == null || parameterName.isBlank())) {
                throw new IllegalArgumentException("filter template requires a parameter");
            }
        }
    }

    /** Sort selection is restricted to named templates with a fixed direction. */
    public record SortTemplate(String templateId, String fieldId, SortDirection direction) {
        public SortTemplate {
            requireText(templateId, "templateId");
            requireText(fieldId, "fieldId");
            Objects.requireNonNull(direction, "direction");
        }
    }

    public enum SortDirection { ASC, DESC }

    public record PagePolicy(int defaultPageSize, int maxPageSize) {
        public PagePolicy {
            if (defaultPageSize < 1 || maxPageSize < 1 || defaultPageSize > maxPageSize) {
                throw new IllegalArgumentException("page policy requires 1 <= defaultPageSize <= maxPageSize");
            }
        }
    }

    public record ExecutionLimits(
            int maxResultRows,
            int timeoutMillis,
            int maxFilterCount,
            int maxSortCount
    ) {
        public ExecutionLimits {
            if (maxResultRows < 1 || timeoutMillis < 1 || maxFilterCount < 0 || maxSortCount < 0) {
                throw new IllegalArgumentException("execution limits must be positive (filter/sort counts may be zero)");
            }
        }
    }

    private static void requireUnique(List<String> values, String description) {
        Set<String> unique = new HashSet<>();
        for (String value : values) {
            requireText(value, description);
            if (!unique.add(value)) {
                throw new IllegalArgumentException("duplicate " + description + ": " + value);
            }
        }
    }

    private static void requireText(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
    }
}
