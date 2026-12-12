package com.mtx.dataplatform.contracts;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Verifies that Query Definition digests cover the complete immutable query contract. */
class QueryDefinitionDigestCalculatorTest {
    private static final String CONTRACT_DIGEST = "a".repeat(64);
    private final QueryDefinitionDigestCalculator calculator = new QueryDefinitionDigestCalculator();

    @Test
    void shouldProduceStableCanonicalContentAndSha256Digest() {
        QueryDefinition definition = definition(identity(CONTRACT_DIGEST));

        assertThat(calculator.canonicalContent(definition))
                .contains("\"digestProfile\":\"RFC8785_JCS_SHA256_V1\"")
                .contains("\"contractDigest\":\"" + CONTRACT_DIGEST + "\"");
        assertThat(calculator.calculate(definition)).hasSize(64).matches("[0-9a-f]{64}");
        assertThat(calculator.calculate(definition)).isEqualTo(calculator.calculate(definition));
    }

    @Test
    void shouldIncludeCompleteExactContractIdentityInDigest() {
        QueryDefinition original = definition(identity(CONTRACT_DIGEST));
        QueryDefinition changedContract = definition(new DatasetReadContractIdentity(
                "dataset.orders", "orders-read", "v2", "schema-v1", CONTRACT_DIGEST));

        assertThat(calculator.calculate(original)).isNotEqualTo(calculator.calculate(changedContract));
    }

    @Test
    void shouldIncludeEveryQueryExecutionConstraintInDigest() {
        QueryDefinition original = definition(identity(CONTRACT_DIGEST));
        QueryDefinition changedPagePolicy = new QueryDefinition(
                original.queryId(), original.queryVersion(), original.contractIdentity(),
                original.logicalObjectId(), original.outputFieldIds(), original.parameters(),
                original.filterTemplates(), original.sortTemplates(),
                new QueryDefinition.PagePolicy(10, 50), original.executionLimits());

        assertThat(calculator.calculate(original)).isNotEqualTo(calculator.calculate(changedPagePolicy));
    }

    @Test
    void shouldPreserveDeclaredArrayOrderAsPartOfDefinition() {
        QueryDefinition original = definition(identity(CONTRACT_DIGEST));
        QueryDefinition reorderedProjection = new QueryDefinition(
                original.queryId(), original.queryVersion(), original.contractIdentity(),
                original.logicalObjectId(), List.of("field.amount", "field.order-id"),
                original.parameters(), original.filterTemplates(), original.sortTemplates(),
                original.pagePolicy(), original.executionLimits());

        assertThat(calculator.calculate(original)).isNotEqualTo(calculator.calculate(reorderedProjection));
    }

    @Test
    void shouldRejectNullDefinition() {
        assertThatThrownBy(() -> calculator.calculate(null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("definition must not be null");
    }

    private static DatasetReadContractIdentity identity(String digest) {
        return new DatasetReadContractIdentity(
                "dataset.orders", "orders-read", "v1", "schema-v1", digest);
    }

    private static QueryDefinition definition(DatasetReadContractIdentity identity) {
        return new QueryDefinition(
                "orders.search", "v1", identity, "orders",
                List.of("field.order-id", "field.amount"),
                List.of(new QueryDefinition.ParameterDefinition(
                        "orderId", FieldDefinition.LogicalType.STRING, true, 64, null)),
                List.of(new QueryDefinition.FilterTemplate(
                        "by-order", "field.order-id", QueryCapability.FilterOperator.EQUALS, "orderId")),
                List.of(new QueryDefinition.SortTemplate(
                        "by-created", "field.created-at", QueryDefinition.SortDirection.DESC)),
                new QueryDefinition.PagePolicy(20, 100),
                new QueryDefinition.ExecutionLimits(1000, 3000, 1, 1));
    }
}
