package com.mtx.dataplatform.dataservice.queryexecution;

import com.mtx.dataplatform.contracts.QueryDefinition;
import com.mtx.dataplatform.contracts.QueryCapability;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Validates caller-controlled query inputs against one already-resolved immutable Query Definition.
 *
 * <p>This boundary accepts template IDs, never caller-supplied field IDs, operators, SQL, or physical
 * identifiers. It performs no publication resolution and has no storage-engine dependency.</p>
 */
public final class QueryRequestValidator {

    public ValidatedQueryRequest validate(QueryDefinition definition, QueryRequest request) {
        Objects.requireNonNull(definition, "definition");
        Objects.requireNonNull(request, "request");

        Map<String, QueryDefinition.ParameterDefinition> parameters = definition.parameters().stream()
                .collect(Collectors.toMap(QueryDefinition.ParameterDefinition::parameterName, Function.identity()));
        for (String suppliedName : request.parameterValues().keySet()) {
            if (!parameters.containsKey(suppliedName)) {
                throw invalid("UNKNOWN_PARAMETER", "Unknown query parameter: " + suppliedName);
            }
        }

        Map<String, QueryDefinition.FilterTemplate> filters = definition.filterTemplates().stream()
                .collect(Collectors.toMap(QueryDefinition.FilterTemplate::templateId, Function.identity()));
        Map<String, QueryDefinition.SortTemplate> sorts = definition.sortTemplates().stream()
                .collect(Collectors.toMap(QueryDefinition.SortTemplate::templateId, Function.identity()));

        List<QueryDefinition.FilterTemplate> selectedFilters = selectTemplates(
                request.filterTemplateIds(), filters, definition.executionLimits().maxFilterCount(), "filter");
        List<QueryDefinition.SortTemplate> selectedSorts = selectTemplates(
                request.sortTemplateIds(), sorts, definition.executionLimits().maxSortCount(), "sort");

        Map<String, Set<Boolean>> parameterShapes = selectedFilters.stream()
                .filter(filter -> filter.parameterName() != null)
                .collect(Collectors.groupingBy(QueryDefinition.FilterTemplate::parameterName,
                        Collectors.mapping(filter -> filter.operator() == QueryCapability.FilterOperator.IN,
                                Collectors.toSet())));
        for (Map.Entry<String, Set<Boolean>> entry : parameterShapes.entrySet()) {
            if (entry.getValue().size() > 1) {
                throw invalid("AMBIGUOUS_PARAMETER_USAGE",
                        "A query parameter cannot be used by both IN and scalar filters: " + entry.getKey());
            }
        }
        Set<String> inParameters = parameterShapes.entrySet().stream()
                .filter(entry -> entry.getValue().contains(Boolean.TRUE))
                .map(Map.Entry::getKey)
                .collect(Collectors.toSet());

        for (QueryDefinition.ParameterDefinition parameter : definition.parameters()) {
            boolean supplied = request.parameterValues().containsKey(parameter.parameterName());
            if (!supplied) {
                if (parameter.required()) {
                    throw invalid("MISSING_PARAMETER", "Required query parameter is missing: "
                            + parameter.parameterName());
                }
                continue;
            }
            Object value = request.parameterValues().get(parameter.parameterName());
            if (value == null) {
                throw invalid("NULL_PARAMETER", "Query parameter must not be null: " + parameter.parameterName());
            }
            if (inParameters.contains(parameter.parameterName())) {
                validateInValues(parameter, value);
            } else {
                validateScalar(parameter, value);
            }
        }

        int pageNumber = request.pageNumber() == null ? 1 : request.pageNumber();
        int pageSize = request.pageSize() == null
                ? definition.pagePolicy().defaultPageSize() : request.pageSize();
        if (pageNumber < 1) {
            throw invalid("INVALID_PAGE_NUMBER", "pageNumber must be at least 1");
        }
        if (pageSize < 1 || pageSize > definition.pagePolicy().maxPageSize()
                || pageSize > definition.executionLimits().maxResultRows()) {
            throw invalid("INVALID_PAGE_SIZE", "pageSize exceeds the query definition limits");
        }

        return new ValidatedQueryRequest(request.parameterValues(), selectedFilters, selectedSorts,
                pageNumber, pageSize);
    }

    private static <T> List<T> selectTemplates(
            List<String> selectedIds, Map<String, T> available, int maximum, String kind
    ) {
        // Duplicate selection is a more precise client error than the resulting count overflow.
        if (selectedIds.stream().distinct().count() != selectedIds.size()) {
            throw invalid("DUPLICATE_" + kind.toUpperCase(), "Selected " + kind + " template IDs must be unique");
        }
        if (selectedIds.size() > maximum) {
            throw invalid("TOO_MANY_" + kind.toUpperCase(), "Selected " + kind + " count exceeds execution limit");
        }
        List<T> selected = new ArrayList<>(selectedIds.size());
        for (String id : selectedIds) {
            T template = available.get(id);
            if (template == null) {
                throw invalid("UNKNOWN_" + kind.toUpperCase() + "_TEMPLATE",
                        "Unknown " + kind + " template: " + id);
            }
            selected.add(template);
        }
        return List.copyOf(selected);
    }

    private static void validateInValues(QueryDefinition.ParameterDefinition parameter, Object value) {
        if (!(value instanceof List<?> values)) {
            throw invalid("INVALID_PARAMETER_TYPE", "IN parameter must be a list: " + parameter.parameterName());
        }
        if (parameter.maxItems() == null || values.isEmpty() || values.size() > parameter.maxItems()) {
            throw invalid("INVALID_PARAMETER_SIZE", "IN parameter item count is outside its declared limit: "
                    + parameter.parameterName());
        }
        for (Object item : values) {
            if (item == null) {
                throw invalid("NULL_PARAMETER_ITEM", "IN parameter items must not be null: "
                        + parameter.parameterName());
            }
            validateScalar(parameter, item);
        }
    }

    private static void validateScalar(QueryDefinition.ParameterDefinition parameter, Object value) {
        boolean valid = switch (parameter.logicalType()) {
            case STRING -> value instanceof String text
                    && (parameter.maxLength() == null || text.length() <= parameter.maxLength());
            case INTEGER -> isInteger(value);
            case LONG -> isLong(value);
            case DECIMAL -> value instanceof BigDecimal || value instanceof BigInteger
                    || value instanceof Byte || value instanceof Short
                    || value instanceof Integer || value instanceof Long;
            case BOOLEAN -> value instanceof Boolean;
            case DATE -> isDate(value);
            case TIMESTAMP -> isTimestamp(value);
            case JSON -> value instanceof Map<?, ?> || value instanceof List<?>
                    || value instanceof String || value instanceof Boolean || value instanceof Number;
        };
        if (!valid) {
            throw invalid("INVALID_PARAMETER_TYPE", "Query parameter has an invalid type or value: "
                    + parameter.parameterName());
        }
    }

    private static boolean isInteger(Object value) {
        if (value instanceof Byte || value instanceof Short || value instanceof Integer) return true;
        if (value instanceof Long number) return number >= Integer.MIN_VALUE && number <= Integer.MAX_VALUE;
        if (value instanceof BigInteger number) {
            return number.compareTo(BigInteger.valueOf(Integer.MIN_VALUE)) >= 0
                    && number.compareTo(BigInteger.valueOf(Integer.MAX_VALUE)) <= 0;
        }
        if (value instanceof BigDecimal number) {
            try { number.intValueExact(); return true; } catch (ArithmeticException ignored) { return false; }
        }
        return false;
    }

    private static boolean isLong(Object value) {
        if (value instanceof Byte || value instanceof Short || value instanceof Integer || value instanceof Long) return true;
        if (value instanceof BigInteger number) {
            return number.compareTo(BigInteger.valueOf(Long.MIN_VALUE)) >= 0
                    && number.compareTo(BigInteger.valueOf(Long.MAX_VALUE)) <= 0;
        }
        if (value instanceof BigDecimal number) {
            try { number.longValueExact(); return true; } catch (ArithmeticException ignored) { return false; }
        }
        return false;
    }

    private static boolean isDate(Object value) {
        if (value instanceof LocalDate) return true;
        if (!(value instanceof String text)) return false;
        try { LocalDate.parse(text); return true; } catch (DateTimeParseException ignored) { return false; }
    }

    private static boolean isTimestamp(Object value) {
        if (value instanceof Instant || value instanceof OffsetDateTime || value instanceof LocalDateTime) return true;
        if (!(value instanceof String text)) return false;
        try { OffsetDateTime.parse(text); return true; } catch (DateTimeParseException ignored) { }
        try { Instant.parse(text); return true; } catch (DateTimeParseException ignored) { }
        try { LocalDateTime.parse(text); return true; } catch (DateTimeParseException ignored) { return false; }
    }

    private static QueryRequestValidationException invalid(String code, String message) {
        return new QueryRequestValidationException(code, message);
    }

    public record QueryRequest(
            Map<String, Object> parameterValues,
            List<String> filterTemplateIds,
            List<String> sortTemplateIds,
            Integer pageNumber,
            Integer pageSize,
            /**
             * 可选的历史已发布 Dataset Version。
             *
             * <p>{@code null} 表示沿用既有默认行为：查询当前 Published Pointer 指向的版本。
             * 显式指定时只查询该版本；版本不存在、未成功发布、不属于该 Dataset 或缺少 Manifest
             * 时查询失败，绝不回退到当前版本。该字段不参与参数、过滤或排序模板校验，
             * 也不能用于绕过 Dataset 级访问控制。</p>
             */
            String datasetVersionId
    ) {
        public QueryRequest {
            Objects.requireNonNull(parameterValues, "parameterValues");
            Objects.requireNonNull(filterTemplateIds, "filterTemplateIds");
            Objects.requireNonNull(sortTemplateIds, "sortTemplateIds");
            parameterValues = QueryParameterValues.immutableCopy(parameterValues);
            filterTemplateIds = List.copyOf(filterTemplateIds);
            sortTemplateIds = List.copyOf(sortTemplateIds);
            if (datasetVersionId != null && datasetVersionId.isBlank()) {
                throw new QueryRequestValidationException(
                        "INVALID_DATASET_VERSION_ID", "datasetVersionId must not be blank when provided");
            }
        }

        /** 保持既有调用方签名：默认查询当前已发布版本。 */
        public QueryRequest(
                Map<String, Object> parameterValues,
                List<String> filterTemplateIds,
                List<String> sortTemplateIds,
                Integer pageNumber,
                Integer pageSize
        ) {
            this(parameterValues, filterTemplateIds, sortTemplateIds, pageNumber, pageSize, null);
        }
    }

    public record ValidatedQueryRequest(
            Map<String, Object> parameterValues,
            List<QueryDefinition.FilterTemplate> filters,
            List<QueryDefinition.SortTemplate> sorts,
            int pageNumber,
            int pageSize
    ) {
        public ValidatedQueryRequest {
            parameterValues = QueryParameterValues.immutableCopy(parameterValues);
            filters = List.copyOf(filters);
            sorts = List.copyOf(sorts);
        }
    }

    public static class QueryRequestValidationException extends IllegalArgumentException {
        private final String code;

        public QueryRequestValidationException(String code, String message) {
            super(message);
            this.code = Objects.requireNonNull(code, "code");
        }

        public String code() { return code; }
    }
}
