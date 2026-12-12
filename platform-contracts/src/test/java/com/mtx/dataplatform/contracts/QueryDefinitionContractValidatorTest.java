package com.mtx.dataplatform.contracts;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Ensures query templates cannot expand the field and operation surface granted by a read contract. */
class QueryDefinitionContractValidatorTest {
    private static final String DIGEST = "a".repeat(64);
    private final QueryDefinitionContractValidator validator = new QueryDefinitionContractValidator();

    @Test
    void shouldAcceptDefinitionWhoseProjectionFiltersAndSortsAreGovernedByContract() {
        DatasetReadContract contract = contract();
        QueryDefinition definition = definition(contract.identity());

        assertThatCode(() -> validator.validate(definition, contract)).doesNotThrowAnyException();
    }

    @Test
    void shouldAllowTemplateCatalogToExceedPerRequestSelectionLimits() {
        DatasetReadContract contract = contract();
        QueryDefinition definition = new QueryDefinition(
                "orders.search", "v1", contract.identity(), "orders",
                List.of("field.order-id"),
                List.of(new QueryDefinition.ParameterDefinition("orderId", FieldDefinition.LogicalType.STRING,
                        true, 64, null)),
                List.of(
                        new QueryDefinition.FilterTemplate("by-order-equals", "field.order-id",
                                QueryCapability.FilterOperator.EQUALS, "orderId"),
                        new QueryDefinition.FilterTemplate("by-order-prefix", "field.order-id",
                                QueryCapability.FilterOperator.EQUALS, "orderId")),
                List.of(
                        new QueryDefinition.SortTemplate("by-order-asc", "field.order-id",
                                QueryDefinition.SortDirection.ASC),
                        new QueryDefinition.SortTemplate("by-order-desc", "field.order-id",
                                QueryDefinition.SortDirection.DESC)),
                new QueryDefinition.PagePolicy(20, 100),
                new QueryDefinition.ExecutionLimits(1000, 3000, 1, 1));

        assertThatCode(() -> validator.validate(definition, contract)).doesNotThrowAnyException();
    }

    @Test
    void shouldRejectProjectionOfNonProjectableField() {
        DatasetReadContract contract = contract();
        QueryDefinition definition = new QueryDefinition(
                "orders.search", "v1", contract.identity(), "orders",
                List.of("field.secret"), List.of(), List.of(), List.of(),
                new QueryDefinition.PagePolicy(20, 100),
                new QueryDefinition.ExecutionLimits(1000, 3000, 0, 0));

        assertThatThrownBy(() -> validator.validate(definition, contract))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("query definition projects a field that is not projectable: field.secret");
    }

    @Test
    void shouldRejectFilterOperatorNotGrantedByContract() {
        DatasetReadContract contract = contract();
        QueryDefinition definition = new QueryDefinition(
                "orders.search", "v1", contract.identity(), "orders",
                List.of("field.order-id"),
                List.of(new QueryDefinition.ParameterDefinition("orderId", FieldDefinition.LogicalType.STRING,
                        true, 64, null)),
                List.of(new QueryDefinition.FilterTemplate("by-order", "field.order-id",
                        QueryCapability.FilterOperator.PREFIX, "orderId")),
                List.of(), new QueryDefinition.PagePolicy(20, 100),
                new QueryDefinition.ExecutionLimits(1000, 3000, 1, 0));

        assertThatThrownBy(() -> validator.validate(definition, contract))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("query definition uses a filter operation not allowed by contract: "
                        + "field.order-id/PREFIX");
    }

    @Test
    void shouldRejectSortOnNonSortableField() {
        DatasetReadContract contract = contract();
        QueryDefinition definition = new QueryDefinition(
                "orders.search", "v1", contract.identity(), "orders",
                List.of("field.order-id"), List.of(), List.of(),
                List.of(new QueryDefinition.SortTemplate("by-secret", "field.secret",
                        QueryDefinition.SortDirection.ASC)),
                new QueryDefinition.PagePolicy(20, 100),
                new QueryDefinition.ExecutionLimits(1000, 3000, 0, 1));

        assertThatThrownBy(() -> validator.validate(definition, contract))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("query definition sorts by a field that is not sortable: field.secret");
    }

    @Test
    void shouldRejectContractIdentityMismatchAndParameterTypeMismatch() {
        DatasetReadContract contract = contract();
        DatasetReadContractIdentity wrongIdentity = new DatasetReadContractIdentity(
                "dataset.orders", "other-contract", "v1", "schema-v1", DIGEST);
        assertThatThrownBy(() -> validator.validate(definition(wrongIdentity), contract))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("query definition is not bound to the supplied exact contract identity");

        QueryDefinition wrongParameterType = new QueryDefinition(
                "orders.search", "v1", contract.identity(), "orders",
                List.of("field.order-id"),
                List.of(new QueryDefinition.ParameterDefinition("orderId", FieldDefinition.LogicalType.LONG,
                        true, null, null)),
                List.of(new QueryDefinition.FilterTemplate("by-order", "field.order-id",
                        QueryCapability.FilterOperator.EQUALS, "orderId")),
                List.of(), new QueryDefinition.PagePolicy(20, 100),
                new QueryDefinition.ExecutionLimits(1000, 3000, 1, 0));
        assertThatThrownBy(() -> validator.validate(wrongParameterType, contract))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("filter parameter type does not match logical field: field.order-id");
    }

    private static QueryDefinition definition(DatasetReadContractIdentity identity) {
        return new QueryDefinition(
                "orders.search", "v1", identity, "orders",
                List.of("field.order-id"),
                List.of(new QueryDefinition.ParameterDefinition("orderId", FieldDefinition.LogicalType.STRING,
                        false, 64, null)),
                List.of(new QueryDefinition.FilterTemplate("by-order", "field.order-id",
                        QueryCapability.FilterOperator.EQUALS, "orderId")),
                List.of(new QueryDefinition.SortTemplate("by-order-id", "field.order-id",
                        QueryDefinition.SortDirection.ASC)),
                new QueryDefinition.PagePolicy(20, 100),
                new QueryDefinition.ExecutionLimits(1000, 3000, 1, 1));
    }

    private static DatasetReadContract contract() {
        var orderId = new FieldDefinition("field.order-id", "orderId",
                FieldDefinition.LogicalType.STRING, false, null, null);
        var secret = new FieldDefinition("field.secret", "secret",
                FieldDefinition.LogicalType.STRING, true, null, null);
        var object = new LogicalObjectDefinition("orders", List.of(orderId, secret),
                new PhysicalMapping("ods_order", "b".repeat(64),
                        Map.of("field.order-id", "order_id", "field.secret", "secret")));
        var capability = new QueryCapability("orders", Map.of(
                "field.order-id", new QueryCapability.FieldCapability(true, true,
                        Set.of(QueryCapability.FilterOperator.EQUALS)),
                "field.secret", new QueryCapability.FieldCapability(false, false, Set.of())));
        return new DatasetReadContract(
                new DatasetReadContractIdentity("dataset.orders", "orders-read", "v1", "schema-v1", DIGEST),
                DatasetReadContract.Status.PUBLISHED, DatasetReadContractDigestCalculator.PROFILE,
                List.of(object), List.of(capability),
                new DatasetReadContract.CompatibilityDeclaration("STRICT", "No implicit coercion in V1"));
    }
}
