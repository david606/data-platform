package com.mtx.dataplatform.contracts;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Ensures digest identity is stable and includes all declared semantic contract content. */
class DatasetReadContractDigestCalculatorTest {
    private static final String SCHEMA_DIGEST = "b".repeat(64);
    private final DatasetReadContractDigestCalculator calculator = new DatasetReadContractDigestCalculator();

    @Test
    void shouldProduceStableDigestIndependentOfLifecycleStatusAndEmbeddedDigest() {
        var draft = contract(DatasetReadContract.Status.DRAFT, "a".repeat(64));
        var published = contract(DatasetReadContract.Status.PUBLISHED, "c".repeat(64));

        assertThat(calculator.calculate(draft)).hasSize(64).matches("[0-9a-f]{64}");
        assertThat(calculator.calculate(draft)).isEqualTo(calculator.calculate(published));
    }

    @Test
    void shouldChangeDigestWhenSemanticFieldDefinitionChanges() {
        var original = contract(DatasetReadContract.Status.DRAFT, "a".repeat(64));
        var changed = contractWithFieldName("orderNumber");

        assertThat(calculator.calculate(original)).isNotEqualTo(calculator.calculate(changed));
    }

    @Test
    void shouldSortSetLikeFilterOperatorsBeforeDigesting() {
        var first = contractWithOperatorSet(new LinkedHashSet<>(List.of(
                QueryCapability.FilterOperator.EQUALS, QueryCapability.FilterOperator.IN)));
        var reversed = new LinkedHashSet<>(List.of(
                QueryCapability.FilterOperator.IN, QueryCapability.FilterOperator.EQUALS));
        var second = contractWithOperatorSet(reversed);

        assertThat(calculator.calculate(first)).isEqualTo(calculator.calculate(second));
    }

    @Test
    void shouldRejectUnknownDigestProfile() {
        var contract = contract(DatasetReadContract.Status.DRAFT, "a".repeat(64), "OTHER_PROFILE");

        assertThatThrownBy(() -> calculator.calculate(contract))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("Unsupported contract digest profile: OTHER_PROFILE");
    }

    private static DatasetReadContract contract(DatasetReadContract.Status status, String digest) {
        return contract(status, digest, DatasetReadContractDigestCalculator.PROFILE);
    }

    private static DatasetReadContract contract(DatasetReadContract.Status status, String digest, String profile) {
        var field = new FieldDefinition("field.order-id", "orderId",
                FieldDefinition.LogicalType.STRING, false, null, null);
        var object = new LogicalObjectDefinition("orders", List.of(field),
                new PhysicalMapping("ods_order", SCHEMA_DIGEST, Map.of("field.order-id", "order_id")));
        var capability = new QueryCapability("orders", Map.of("field.order-id",
                new QueryCapability.FieldCapability(true, false,
                        Set.of(QueryCapability.FilterOperator.EQUALS))));
        return new DatasetReadContract(
                new DatasetReadContractIdentity("dataset.orders", "orders-read", "v1", "schema-v1", digest),
                status, profile, List.of(object), List.of(capability),
                new DatasetReadContract.CompatibilityDeclaration("STRICT", "No implicit coercion in V1"));
    }

    private static DatasetReadContract contractWithFieldName(String name) {
        var field = new FieldDefinition("field.order-id", name,
                FieldDefinition.LogicalType.STRING, false, null, null);
        var object = new LogicalObjectDefinition("orders", List.of(field),
                new PhysicalMapping("ods_order", SCHEMA_DIGEST, Map.of("field.order-id", "order_id")));
        var capability = new QueryCapability("orders", Map.of("field.order-id",
                new QueryCapability.FieldCapability(true, false,
                        Set.of(QueryCapability.FilterOperator.EQUALS))));
        return new DatasetReadContract(
                new DatasetReadContractIdentity("dataset.orders", "orders-read", "v1", "schema-v1", "a".repeat(64)),
                DatasetReadContract.Status.DRAFT, DatasetReadContractDigestCalculator.PROFILE,
                List.of(object), List.of(capability),
                new DatasetReadContract.CompatibilityDeclaration("STRICT", "No implicit coercion in V1"));
    }

    private static DatasetReadContract contractWithOperatorSet(Set<QueryCapability.FilterOperator> operators) {
        var field = new FieldDefinition("field.order-id", "orderId",
                FieldDefinition.LogicalType.STRING, false, null, null);
        var object = new LogicalObjectDefinition("orders", List.of(field),
                new PhysicalMapping("ods_order", SCHEMA_DIGEST, Map.of("field.order-id", "order_id")));
        var capability = new QueryCapability("orders", Map.of("field.order-id",
                new QueryCapability.FieldCapability(true, false, operators)));
        return new DatasetReadContract(
                new DatasetReadContractIdentity("dataset.orders", "orders-read", "v1", "schema-v1", "a".repeat(64)),
                DatasetReadContract.Status.DRAFT, DatasetReadContractDigestCalculator.PROFILE,
                List.of(object), List.of(capability),
                new DatasetReadContract.CompatibilityDeclaration("STRICT", "No implicit coercion in V1"));
    }
}
