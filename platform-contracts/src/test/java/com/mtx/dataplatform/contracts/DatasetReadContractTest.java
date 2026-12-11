package com.mtx.dataplatform.contracts;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Covers immutability and cross-reference invariants of the public read-contract model. */
class DatasetReadContractTest {
    private static final String DIGEST = "a".repeat(64);

    @Test
    void shouldCreateContractWithExactIdentityAndDefensiveCollections() {
        var field = new FieldDefinition("field.order-id", "orderId",
                FieldDefinition.LogicalType.STRING, false, null, null);
        var columns = new java.util.HashMap<>(Map.of("field.order-id", "order_id"));
        var mapping = new PhysicalMapping("ods_order", DIGEST, columns);
        var fields = new java.util.ArrayList<>(List.of(field));
        var object = new LogicalObjectDefinition("orders", fields, mapping);
        var capabilities = new java.util.HashMap<>(Map.of("field.order-id",
                new QueryCapability.FieldCapability(true, false, Set.of(QueryCapability.FilterOperator.EQUALS))));
        var queryCapability = new QueryCapability("orders", capabilities);

        var contract = new DatasetReadContract(
                new DatasetReadContractIdentity("dataset.orders", "orders-read", "v1", "schema-v1", DIGEST),
                DatasetReadContract.Status.PUBLISHED, "RFC8785_JCS_SHA256_V1",
                List.of(object), List.of(queryCapability),
                new DatasetReadContract.CompatibilityDeclaration("STRICT", "No implicit coercion in V1"));

        columns.put("field.other", "other");
        fields.clear();
        capabilities.clear();

        assertThat(contract.logicalObjects()).hasSize(1);
        assertThat(contract.logicalObjects().getFirst().fields()).hasSize(1);
        assertThat(contract.logicalObjects().getFirst().physicalMapping().fieldColumns())
                .containsOnlyKeys("field.order-id");
        assertThat(contract.queryCapabilities().getFirst().fields()).containsOnlyKeys("field.order-id");
        assertThatThrownBy(() -> contract.logicalObjects().clear())
                .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void shouldRejectPhysicalMappingThatDoesNotCoverEveryLogicalField() {
        var field = new FieldDefinition("field.order-id", "orderId",
                FieldDefinition.LogicalType.STRING, false, null, null);
        assertThatThrownBy(() -> new LogicalObjectDefinition("orders", List.of(field),
                new PhysicalMapping("ods_order", DIGEST, Map.of("field.other", "other"))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("physical mappings must cover every field exactly once");
    }

    @Test
    void shouldRejectQueryCapabilityForUnknownField() {
        var field = new FieldDefinition("field.order-id", "orderId",
                FieldDefinition.LogicalType.STRING, false, null, null);
        var object = new LogicalObjectDefinition("orders", List.of(field),
                new PhysicalMapping("ods_order", DIGEST, Map.of("field.order-id", "order_id")));
        var capability = new QueryCapability("orders", Map.of("field.unknown",
                new QueryCapability.FieldCapability(true, false, Set.of())));

        assertThatThrownBy(() -> new DatasetReadContract(
                new DatasetReadContractIdentity("dataset.orders", "orders-read", "v1", "schema-v1", DIGEST),
                DatasetReadContract.Status.DRAFT, "RFC8785_JCS_SHA256_V1",
                List.of(object), List.of(capability),
                new DatasetReadContract.CompatibilityDeclaration("STRICT", "No implicit coercion")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("query capability references an unknown field");
    }

    @Test
    void shouldRejectInvalidDigestAndDecimalDefinition() {
        assertThatThrownBy(() -> new DatasetReadContractIdentity(
                "dataset.orders", "orders-read", "v1", "schema-v1", "not-a-digest"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new FieldDefinition("field.amount", "amount",
                FieldDefinition.LogicalType.DECIMAL, false, 10, 11))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("scale must not exceed precision");
    }
}
