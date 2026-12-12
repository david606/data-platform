package com.mtx.dataplatform.dataservice.queryexecution;

import com.mtx.dataplatform.contracts.DatasetReadContractIdentity;
import com.mtx.dataplatform.contracts.FieldDefinition;
import com.mtx.dataplatform.contracts.QueryCapability;
import com.mtx.dataplatform.contracts.QueryDefinition;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class QueryRequestValidatorTest {

    private final QueryRequestValidator validator = new QueryRequestValidator();

    @Test
    void shouldApplyDefaultPageAndResolveOnlyNamedTemplates() {
        var result = validator.validate(definition(), request(Map.of("orderId", "A-100"),
                List.of("by-order"), List.of("by-order-id"), null, null));

        assertThat(result.pageNumber()).isEqualTo(1);
        assertThat(result.pageSize()).isEqualTo(20);
        assertThat(result.filters()).extracting(QueryDefinition.FilterTemplate::templateId)
                .containsExactly("by-order");
        assertThat(result.sorts()).extracting(QueryDefinition.SortTemplate::templateId)
                .containsExactly("by-order-id");
    }

    @Test
    void shouldRejectUnknownAndMissingParameters() {
        assertInvalid("UNKNOWN_PARAMETER", () -> validator.validate(definition(),
                request(Map.of("unexpected", "x"), List.of(), List.of(), 1, 20)));
        assertInvalid("MISSING_PARAMETER", () -> validator.validate(definition(),
                request(Map.of(), List.of(), List.of(), 1, 20)));
    }

    @Test
    void shouldRejectInvalidParameterTypesAndStringLengths() {
        assertInvalid("INVALID_PARAMETER_TYPE", () -> validator.validate(definition(),
                request(Map.of("orderId", 100), List.of(), List.of(), 1, 20)));
        assertInvalid("INVALID_PARAMETER_TYPE", () -> validator.validate(definition(),
                request(Map.of("orderId", "this-value-is-too-long"), List.of(), List.of(), 1, 20)));
    }

    @Test
    void shouldRejectUnknownDuplicateAndExcessiveTemplates() {
        assertInvalid("UNKNOWN_FILTER_TEMPLATE", () -> validator.validate(definition(),
                request(Map.of("orderId", "A"), List.of("caller-field"), List.of(), 1, 20)));
        assertInvalid("DUPLICATE_FILTER", () -> validator.validate(definition(),
                request(Map.of("orderId", "A"), List.of("by-order", "by-order"), List.of(), 1, 20)));
        assertInvalid("DUPLICATE_SORT", () -> validator.validate(definition(),
                request(Map.of("orderId", "A"), List.of(), List.of("by-order-id", "by-order-id"), 1, 20)));
        assertInvalid("TOO_MANY_SORT", () -> validator.validate(definition(),
                request(Map.of("orderId", "A"), List.of(), List.of("by-order-id", "by-created-at"), 1, 20)));
    }

    @Test
    void shouldEnforcePageAndExecutionLimits() {
        assertInvalid("INVALID_PAGE_NUMBER", () -> validator.validate(definition(),
                request(Map.of("orderId", "A"), List.of(), List.of(), 0, 20)));
        assertInvalid("INVALID_PAGE_SIZE", () -> validator.validate(definition(),
                request(Map.of("orderId", "A"), List.of(), List.of(), 1, 101)));
    }


    @Test
    void shouldApplyMaxResultRowsIndependentlyOfPagePolicyMaximum() {
        var base = definition();
        var limited = new QueryDefinition(base.queryId(), base.queryVersion(), base.contractIdentity(),
                base.logicalObjectId(), base.outputFieldIds(), base.parameters(), base.filterTemplates(),
                base.sortTemplates(), base.pagePolicy(),
                new QueryDefinition.ExecutionLimits(10, 3_000, 1, 1));

        var result = validator.validate(limited, request(Map.of("orderId", "A"),
                List.of(), List.of(), 1, 10));

        assertThat(result.pageSize()).isEqualTo(10);
        assertInvalid("INVALID_PAGE_SIZE", () -> validator.validate(limited,
                request(Map.of("orderId", "A"), List.of(), List.of(), 1, 11)));
    }

    @Test
    void shouldAllowUnaryNullCheckFiltersWithoutParameterShapeGroupingFailure() {
        var base = definition();
        var withNullChecks = new QueryDefinition(base.queryId(), base.queryVersion(), base.contractIdentity(),
                base.logicalObjectId(), base.outputFieldIds(), base.parameters(),
                List.of(new QueryDefinition.FilterTemplate("is-order-null", "field.order-id",
                                QueryCapability.FilterOperator.IS_NULL, null),
                        new QueryDefinition.FilterTemplate("is-order-not-null", "field.order-id",
                                QueryCapability.FilterOperator.IS_NOT_NULL, null)),
                base.sortTemplates(), base.pagePolicy(),
                new QueryDefinition.ExecutionLimits(100, 3_000, 2, 1));

        var result = validator.validate(withNullChecks, request(Map.of("orderId", "A"),
                List.of("is-order-null", "is-order-not-null"), List.of(), 1, 20));

        assertThat(result.filters()).extracting(QueryDefinition.FilterTemplate::operator)
                .containsExactly(QueryCapability.FilterOperator.IS_NULL,
                        QueryCapability.FilterOperator.IS_NOT_NULL);
    }

    @Test
    void shouldRejectOneParameterUsedByBothInAndScalarFilters() {
        var identity = new DatasetReadContractIdentity(
                "dataset.orders", "orders-read", "contract-v1", "schema-v1", "a".repeat(64));
        var definition = new QueryDefinition(
                "orders.search", "v1", identity, "orders", List.of("field.order-id"),
                List.of(new QueryDefinition.ParameterDefinition(
                        "orderId", FieldDefinition.LogicalType.STRING, true, 10, 10)),
                List.of(
                        new QueryDefinition.FilterTemplate("by-order", "field.order-id",
                                QueryCapability.FilterOperator.EQUALS, "orderId"),
                        new QueryDefinition.FilterTemplate("by-orders", "field.order-id",
                                QueryCapability.FilterOperator.IN, "orderId")),
                List.of(), new QueryDefinition.PagePolicy(20, 100),
                new QueryDefinition.ExecutionLimits(100, 3_000, 2, 1));

        assertInvalid("AMBIGUOUS_PARAMETER_USAGE", () -> validator.validate(definition,
                request(Map.of("orderId", "A-100"), List.of("by-order", "by-orders"), List.of(), 1, 20)));
    }

    @Test
    void shouldDetachAndDeepFreezeNestedParameterValues() {
        var nested = new java.util.ArrayList<Object>();
        nested.add("before");
        var source = new java.util.LinkedHashMap<String, Object>();
        source.put("payload", nested);
        var request = new QueryRequestValidator.QueryRequest(source, List.of(), List.of(), 1, 20);
        nested.add("after");
        source.put("later", "not-captured");

        assertThat(request.parameterValues()).containsOnlyKeys("payload");
        assertThat((List<?>) request.parameterValues().get("payload")).hasSize(1);
        assertThat(((List<?>) request.parameterValues().get("payload")).get(0)).isEqualTo("before");
        assertThatThrownBy(() -> ((List<Object>) request.parameterValues().get("payload")).add("mutate"))
                .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void shouldRejectCyclicAndNonStringKeyParameterObjects() {
        var cyclic = new java.util.LinkedHashMap<String, Object>();
        cyclic.put("self", cyclic);
        assertThatThrownBy(() -> request(Map.of("orderId", cyclic), List.of(), List.of(), 1, 20))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("cyclic");
        var invalidKeys = new java.util.LinkedHashMap<Object, Object>();
        invalidKeys.put(1, "value");
        assertThatThrownBy(() -> new QueryRequestValidator.QueryRequest(
                Map.of("payload", invalidKeys), List.of(), List.of(), 1, 20))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("keys");
    }

    private static void assertInvalid(String code, Runnable action) {
        assertThatThrownBy(action::run)
                .isInstanceOf(QueryRequestValidator.QueryRequestValidationException.class)
                .extracting(exception -> ((QueryRequestValidator.QueryRequestValidationException) exception).code())
                .isEqualTo(code);
    }

    private static QueryRequestValidator.QueryRequest request(
            Map<String, Object> parameters, List<String> filters, List<String> sorts, Integer page, Integer size
    ) {
        return new QueryRequestValidator.QueryRequest(parameters, filters, sorts, page, size);
    }

    private static QueryDefinition definition() {
        var identity = new DatasetReadContractIdentity(
                "dataset.orders", "orders-read", "contract-v1", "schema-v1", "a".repeat(64));
        return new QueryDefinition(
                "orders.search", "v1", identity, "orders",
                List.of("field.order-id"),
                List.of(new QueryDefinition.ParameterDefinition(
                        "orderId", FieldDefinition.LogicalType.STRING, true, 10, null)),
                List.of(new QueryDefinition.FilterTemplate(
                        "by-order", "field.order-id", QueryCapability.FilterOperator.EQUALS, "orderId")),
                List.of(
                        new QueryDefinition.SortTemplate(
                                "by-order-id", "field.order-id", QueryDefinition.SortDirection.ASC),
                        new QueryDefinition.SortTemplate(
                                "by-created-at", "field.created-at", QueryDefinition.SortDirection.DESC)),
                new QueryDefinition.PagePolicy(20, 100),
                new QueryDefinition.ExecutionLimits(100, 3_000, 1, 1));
    }
}
